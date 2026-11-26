"""PEP 578 audit-hook gate for Python plugins.

Enforces capability checks at the CPython action point (`socket.connect`,
`os.system`, `open`, `ctypes.dlopen`, etc.) regardless of how a plugin obtained
the callable (e.g. `sys.modules["socket"]`).
"""

import json
import os
import re
import sys
import threading
import time
from collections import deque
from types import MappingProxyType
from typing import Dict, Optional

__all__ = [
    "install",
    "set_bridge",
    "uninstall",
    "get_journal",
    "get_journal_json",
    "get_profile",
    "clear_plugin",
    "note_denied_class",
    "plugin_frame_owner",
    "register_owner",
    "forget_owner",
]

PERM_UI = "ui"
PERM_MESSAGES_READ = "messages.read"
PERM_MESSAGES_SEND = "messages.send"
PERM_NETWORK = "network"
PERM_FILES = "files"
PERM_INTENTS = "intents"
PERM_SETTINGS = "settings"
PERM_HOOKS = "hooks"
PERM_NATIVE = "native"

_ELYX_PLUGIN_NAMESPACE = "ElyxPlugins"
_ELYX_DIR_MARKERS = ("ElyxPlugins", ".elyx_extracted", "elyx_extracted", "elyx_local_libs")
_MAX_FRAMES = 64

# Recursion guard: sys._getframe and path resolution can emit audit events.
_local = threading.local()

_DENY_ALWAYS = MappingProxyType({
    "os.system": "run a shell command",
    "os.exec": "replace the process image",
    "os.spawn": "spawn a process",
    "os.posix_spawn": "spawn a process",
    "os.startfile": "spawn a process",
    "os.fork": "fork the process",
    "os.forkpty": "fork the process",
    "subprocess.Popen": "start a subprocess",
    "sys.addaudithook": "install an audit hook",
    "sys.settrace": "trace other code",
    "sys.setprofile": "profile other code",
    "sys._current_frames": "read other threads' stacks",
})

_NATIVE = MappingProxyType({
    "ctypes.dlopen": "load a native library",
    "ctypes.dlsym": "resolve a native symbol",
    "ctypes.dlsym/handle": "resolve a native symbol",
    "ctypes.dlclose": "unload a native library",
    "ctypes.call_function": "call a native function",
    "ctypes.cdata": "cast a raw memory address",
    "ctypes.cdata/buffer": "wrap raw memory",
    "ctypes.string_at": "read raw memory",
    "ctypes.wstring_at": "read raw memory",
    "ctypes.set_exception": "hijack native error handling",
    "ctypes.addressof": "take the address of an object",
    "ctypes.create_string_buffer": "allocate a raw buffer",
    "ctypes.create_unicode_buffer": "allocate a raw buffer",
    "ctypes.get_errno": "read the native error code",
    "ctypes.set_errno": "set the native error code",
    "ctypes.get_last_error": "read the native error code",
    "ctypes.set_last_error": "set the native error code",
})

_NETWORK = MappingProxyType({
    "socket.connect": "connect to the network",
    "socket.bind": "listen on a socket",
    "socket.sendto": "send network data",
    "socket.getaddrinfo": "resolve a host name",
    "socket.gethostbyname": "resolve a host name",
    "socket.gethostbyaddr": "resolve a host name",
    "socket.sethostname": "change the host name",
    "urllib.Request": "make an HTTP request",
    "ftplib.connect": "connect to the network",
    "imaplib.open": "connect to the network",
    "poplib.connect": "connect to the network",
    "smtplib.connect": "connect to the network",
    "nntplib.connect": "connect to the network",
    "telnetlib.Telnet.open": "connect to the network",
})

_DATABASE = MappingProxyType({
    "sqlite3.connect": "open a database",
    "sqlite3.connect/handle": "open a database",
})

_FILES = MappingProxyType({
    "open": 0,
    "os.remove": 0,
    "os.rename": (0, 1),
    "os.rmdir": 0,
    "os.mkdir": 0,
    "os.chdir": 0,
    "os.chmod": 0,
    "os.chown": 0,
    "os.truncate": 0,
    "os.link": (0, 1),
    "os.symlink": (0, 1),
    "os.utime": 0,
    "os.listdir": 0,
    "os.scandir": 0,
    "glob.glob": 0,
    "pathlib.Path.glob": 1,
    "shutil.copyfile": (0, 1),
    "shutil.copymode": 0,
    "shutil.copystat": 0,
    "shutil.copytree": (0, 1),
    "shutil.move": (0, 1),
    "shutil.rmtree": 0,
    "shutil.unpack_archive": 0,
    "tempfile.mkstemp": 0,
})

_FRAME_ATTRS = frozenset({"f_globals", "f_builtins", "f_locals"})

_JOURNAL_ONLY = frozenset({
    "exec",
    "compile",
    "import",
    "marshal.loads",
    "pickle.find_class",
    "code.__new__",
    "builtins.input",
})

_WATCHED = frozenset(
    set(_DENY_ALWAYS)
    | set(_NATIVE)
    | set(_NETWORK)
    | set(_FILES)
    | set(_DATABASE)
    | set(_JOURNAL_ONLY)
)

_cat = {}
for _e in _DENY_ALWAYS:
    _cat[_e] = "process" if _e.startswith(("os.", "subprocess")) else "introspection"
for _e in _NATIVE:
    _cat[_e] = "native"
for _e in _NETWORK:
    _cat[_e] = "network"
for _e in _FILES:
    _cat[_e] = "files"
for _e in _DATABASE:
    _cat[_e] = "database"
for _e in _JOURNAL_ONLY:
    _cat[_e] = (
        "code"
        if _e in ("exec", "compile", "marshal.loads", "code.__new__", "pickle.find_class")
        else "misc"
    )
_cat["import"] = "imports"
_cat["object.__getattr__"] = "introspection"
_cat["java class"] = "reflection"
_CATEGORY = MappingProxyType(_cat)
del _cat


# ---- Journal ----

_JOURNAL_LIMIT = 400
_journal = deque(maxlen=_JOURNAL_LIMIT)
_profile: Dict[str, Dict[str, Dict[str, int]]] = {}
_journal_lock = threading.Lock()
_LOOKBACK = 8


def _recent(count: int):
    total = len(_journal)
    return [_journal[i] for i in range(total - 1, max(-1, total - count - 1), -1)]


def _relation(candidate: dict, entry: dict) -> Optional[str]:
    if candidate["plugin"] != entry["plugin"] or candidate["event"] != entry["event"]:
        return None
    if entry["event"] != "import" or candidate["allowed"] != entry["allowed"]:
        return None
    old_detail, new_detail = candidate["detail"], entry["detail"]
    if not old_detail or not new_detail:
        return None
    if new_detail.startswith(old_detail + "."):
        return "child"
    if old_detail.startswith(new_detail + "."):
        return "parent"
    return None


def _repeats(previous: dict, entry: dict) -> bool:
    return (
        previous["plugin"] == entry["plugin"]
        and previous["event"] == entry["event"]
        and previous["detail"] == entry["detail"]
        and previous["allowed"] == entry["allowed"]
    )


def _record(plugin_id: str, event: str, detail: Optional[str], allowed: bool) -> None:
    category = _CATEGORY.get(event, "misc")
    entry = {
        "ts": int(time.time() * 1000),
        "plugin": plugin_id,
        "event": event,
        "category": category,
        "detail": (detail or "")[:200],
        "allowed": allowed,
        "count": 1,
    }
    with _journal_lock:
        for candidate in _recent(_LOOKBACK):
            relation = _relation(candidate, entry)
            if relation == "child":
                candidate["detail"] = entry["detail"]
                candidate["ts"] = entry["ts"]
                return
            if relation == "parent":
                candidate["ts"] = entry["ts"]
                return
        previous = _journal[-1] if _journal else None
        if previous is not None and _repeats(previous, entry):
            previous["count"] = previous.get("count", 1) + 1
            previous["ts"] = entry["ts"]
        else:
            _journal.append(entry)
        per_plugin = _profile.setdefault(plugin_id, {})
        bucket = per_plugin.setdefault(category, {"allowed": 0, "denied": 0})
        bucket["allowed" if allowed else "denied"] += 1


def get_journal(plugin_id: Optional[str] = None, limit: int = 100):
    with _journal_lock:
        items = [dict(e) for e in _journal if plugin_id is None or e["plugin"] == plugin_id]
    if limit <= 0:
        return []
    return items[-limit:]


def get_journal_json(plugin_id: Optional[str] = None, limit: int = 100) -> str:
    try:
        return json.dumps(get_journal(plugin_id=plugin_id, limit=limit), ensure_ascii=False)
    except Exception:
        return "[]"


def get_profile(plugin_id: Optional[str] = None):
    with _journal_lock:
        if plugin_id is None:
            return {
                pid: {cat: dict(counts) for cat, counts in cats.items()}
                for pid, cats in _profile.items()
            }
        cats = _profile.get(plugin_id, {})
        return {cat: dict(counts) for cat, counts in cats.items()}


def note_denied_class(plugin_id: str, name: str, permission: str) -> None:
    _record(plugin_id, "java class", name, False)


def clear_plugin(plugin_id: Optional[str] = None) -> None:
    with _journal_lock:
        if plugin_id is None:
            _profile.clear()
            _journal.clear()
            return
        _profile.pop(plugin_id, None)
        kept = [e for e in _journal if e["plugin"] != plugin_id]
        _journal.clear()
        _journal.extend(kept)


# ---- Owner & path resolution ----

_owner_files: Dict[str, str] = {}
_path_owner_cache: Dict[str, Optional[str]] = {}
_context_state = threading.local()
_plugins_dir_cached: Optional[str] = None


def _plugins_dir_path() -> Optional[str]:
    global _plugins_dir_cached
    if _plugins_dir_cached is not None:
        return _plugins_dir_cached
    bridge = _current_bridge()
    if bridge is not None:
        getter = getattr(bridge, "get_plugins_dir", None)
        if callable(getter):
            try:
                path = getter()
                if path:
                    _plugins_dir_cached = path
                    return path
            except Exception:
                pass
    try:
        from com.exteragram.messenger.plugins import PluginsController
        path = PluginsController.getInstance().pluginsDir.getAbsolutePath()
        if path:
            _plugins_dir_cached = path
            return path
    except Exception:
        pass
    return None


def _drop_owner_cache(full: str, drop_unowned: bool) -> None:
    for cached_path, cached_owner in list(_path_owner_cache.items()):
        if (drop_unowned and cached_owner is None) or os.path.normcase(os.path.abspath(cached_path)) == full:
            _path_owner_cache.pop(cached_path, None)


def register_owner(path: str, plugin_id: str) -> None:
    full = os.path.normcase(os.path.abspath(path))
    _owner_files[full] = plugin_id
    _drop_owner_cache(full, True)


def forget_owner(path: str) -> None:
    full = os.path.normcase(os.path.abspath(path))
    _owner_files.pop(full, None)
    _drop_owner_cache(full, False)


_VALID_PLUGIN_ID_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9_-]{1,31}$")


def _installed_plugin_owner(full: str) -> Optional[str]:
    root = _plugins_dir_path()
    head, tail = os.path.split(full)
    if root:
        if os.path.normcase(head) != os.path.normcase(os.path.abspath(root)):
            return None
    elif os.path.basename(head).lower() != "plugins":
        return None
    for suffix in (".plugin", ".py"):
        if tail.endswith(suffix):
            name = tail[: -len(suffix)]
            return name if (name.isidentifier() or _VALID_PLUGIN_ID_RE.match(name)) else None
    return None


def _resolve_owner(path: str) -> Optional[str]:
    bridge = _current_bridge()
    if bridge is not None:
        resolver = getattr(bridge, "_resolve_owner", None)
        if callable(resolver):
            try:
                owner = resolver(path)
                if owner is not None:
                    return owner
            except Exception:
                pass

    full = os.path.normcase(os.path.abspath(path))
    owner = _owner_files.get(full)
    if owner is not None:
        return owner
    owner = _installed_plugin_owner(full)
    if owner is not None:
        return owner
    parts = full.replace("\\", "/").split("/")
    for marker in _ELYX_DIR_MARKERS:
        marker_norm = os.path.normcase(marker)
        for index, part in enumerate(parts):
            if os.path.normcase(part) == marker_norm and index + 1 < len(parts) and parts[index + 1]:
                return parts[index + 1]
    return None


def _owner_of_frame(frame) -> Optional[str]:
    module_name = frame.f_globals.get("__name__", "")
    if isinstance(module_name, str) and module_name.startswith(_ELYX_PLUGIN_NAMESPACE + "."):
        parts = module_name.split(".")
        if len(parts) > 1 and parts[1]:
            return parts[1]

    path = frame.f_code.co_filename
    if not path or path.startswith("<"):
        return None
    if path in _path_owner_cache:
        return _path_owner_cache[path]
    try:
        owner = _resolve_owner(path)
    except Exception:
        owner = None
    _path_owner_cache[path] = owner
    return owner


def plugin_frame_owner() -> Optional[str]:
    """Identify the plugin executing on the call stack (or None for app/SDK)."""
    try:
        frame = sys._getframe(1)
    except Exception:
        frame = None
    barrier = getattr(_context_state, "import_barrier", None)
    depth = 0
    first = None
    others = None
    while frame is not None and depth < _MAX_FRAMES:
        if frame is barrier:
            break
        owner = _owner_of_frame(frame)
        if owner is not None:
            if first is None:
                first = owner
            elif owner != first:
                if others is None:
                    others = []
                if owner not in others:
                    others.append(owner)
        frame = frame.f_back
        depth += 1
    if others is None:
        return first
    return _least_trusted([first] + others)


_RANKED_PERMISSIONS = (
    PERM_HOOKS,
    PERM_NATIVE,
    PERM_FILES,
    PERM_NETWORK,
    PERM_MESSAGES_SEND,
    PERM_MESSAGES_READ,
    PERM_SETTINGS,
)


def _least_trusted(owners):
    bridge = _current_bridge()
    if bridge is None:
        return owners[0]
    best = owners[0]
    best_score = None
    for owner in owners:
        try:
            score = sum(1 for perm in _RANKED_PERMISSIONS if bridge.has_permission(perm, owner))
        except Exception:
            score = 0
        if best_score is None or score < best_score:
            best, best_score = owner, score
    return best


# ---- Default Android runtime bridge ----

class _DefaultAndroidBridge:
    PERM_NATIVE = PERM_NATIVE
    PERM_NETWORK = PERM_NETWORK
    PERM_FILES = PERM_FILES
    PERM_HOOKS = PERM_HOOKS

    def __init__(self):
        self._context_state = _context_state
        self._logged_denials = set()
        self._permissions_cls = None
        self._notice_cls = None
        self._controller_cls = None

    def _perms(self):
        if self._permissions_cls is None:
            from com.exteragram.messenger.plugins.security import PluginPermissions
            self._permissions_cls = PluginPermissions
        return self._permissions_cls

    def _notice(self):
        if self._notice_cls is None:
            from com.exteragram.messenger.plugins.security import PluginDenialNotice
            self._notice_cls = PluginDenialNotice
        return self._notice_cls

    def _controller(self):
        if self._controller_cls is None:
            from com.exteragram.messenger.plugins import PluginsController
            self._controller_cls = PluginsController
        return self._controller_cls

    def plugin_frame_owner(self) -> Optional[str]:
        return plugin_frame_owner()

    def _owner_of_frame(self, frame) -> Optional[str]:
        return _owner_of_frame(frame)

    def _resolve_owner(self, path: str) -> Optional[str]:
        return None

    def _register_owner(self, path: str, plugin_id: str) -> None:
        register_owner(path, plugin_id)

    def unsafe_mode(self) -> bool:
        try:
            return bool(self._perms().isUnsafeMode())
        except Exception:
            return False

    def has_permission(self, perm: str, plugin_id: Optional[str] = None) -> bool:
        if plugin_id is None:
            return True
        if self.unsafe_mode():
            return True
        try:
            return bool(self._perms().has(plugin_id, perm))
        except Exception:
            return False

    def require_permission(
        self,
        perm: str,
        what: str,
        detail: Optional[str] = None,
        plugin_id: Optional[str] = None,
    ) -> None:
        if plugin_id is None or self.unsafe_mode():
            return
        try:
            allowed = bool(self._perms().check(plugin_id, perm, what))
        except Exception:
            return
        if not allowed:
            where = what if detail is None else f"{what} ({detail})"
            raise _denial(PermissionError(
                f"plugin {plugin_id!r} is not allowed to {where}: missing the {perm!r} "
                f"permission. Declare it in __permissions__ and grant it on the plugin's screen."
            ))

    def log_denial(self, plugin_id: str, event: str, what: str) -> None:
        mark = f"{plugin_id}|{event}"
        if mark in self._logged_denials:
            return
        self._logged_denials.add(mark)
        if event in _NETWORK:
            try:
                self._notice().note(plugin_id, PERM_NETWORK)
            except Exception:
                pass
        try:
            from android_utils import log
            log(f"plugin {plugin_id!r}: {what} refused ({event})")
        except Exception:
            pass

    def get_plugins_dir(self) -> Optional[str]:
        try:
            return self._controller().getInstance().pluginsDir.getAbsolutePath()
        except Exception:
            return None

    def get_files_dir(self) -> Optional[str]:
        plugins_dir = self.get_plugins_dir()
        if plugins_dir:
            return os.path.dirname(os.path.abspath(plugins_dir))
        try:
            import file_utils
            return file_utils.get_files_dir()
        except Exception:
            return None

    def is_own_file(self, plugin_id: str, path: str) -> bool:
        return _default_is_own_file(plugin_id, path, self.get_plugins_dir())


def _default_is_own_file(
    plugin_id: str,
    path: Optional[str],
    plugins_dir: Optional[str] = None,
) -> bool:
    if not path or not plugin_id:
        return False
    root = plugins_dir or _plugins_dir_path()
    if not root:
        return False
    try:
        target = os.path.realpath(path)
        root_real = os.path.realpath(root)
    except Exception:
        return False
    for private_dir in _PLUGIN_PRIVATE_DIRS:
        own_dir = os.path.join(root_real, private_dir, plugin_id)
        if _within(target, own_dir):
            return True
    for suffix in (".plugin", ".py"):
        if target == os.path.join(root_real, plugin_id + suffix):
            return True
    return False


# ---- Hook enforcement ----

def _arg(args, index):
    try:
        return args[index]
    except Exception:
        return None


def _as_text(value) -> Optional[str]:
    if value is None:
        return None
    try:
        if isinstance(value, (str, bytes, os.PathLike)):
            return os.fsdecode(value)
        return str(value)
    except Exception:
        return None


_runtime_prefixes = None


def _runtime_paths():
    global _runtime_prefixes
    if _runtime_prefixes is not None:
        return _runtime_prefixes
    prefixes = set()
    try:
        for path in (sys.prefix, sys.base_prefix, os.path.dirname(os.__file__)):
            if path:
                prefixes.add(os.path.realpath(path))
        for entry in list(sys.path):
            if entry and os.path.isabs(entry):
                prefixes.add(os.path.realpath(entry))
        for entry in list(prefixes):
            marker = os.sep + "chaquopy" + os.sep
            index = entry.find(marker)
            if index > 0:
                prefixes.add(entry[: index + len(marker) - 1])
    except Exception:
        pass
    _runtime_prefixes = tuple(sorted(prefixes))
    return _runtime_prefixes


def _is_runtime_file(path: Optional[str]) -> bool:
    if not path:
        return False
    try:
        target = os.path.realpath(path)
    except Exception:
        target = path
    for prefix in _runtime_paths():
        if target == prefix or target.startswith(prefix + os.sep):
            return True
    return False


def _is_own_file(plugin_id: str, path: Optional[str], bridge=None) -> bool:
    if not path:
        return False
    active_bridge = bridge if bridge is not None else _current_bridge()
    if active_bridge is not None:
        checker = getattr(active_bridge, "is_own_file", None)
        if callable(checker):
            try:
                return bool(checker(plugin_id, path))
            except Exception:
                pass
    try:
        from file_utils import _is_own_path
        return bool(_is_own_path(plugin_id, path))
    except Exception:
        pass
    return _default_is_own_file(plugin_id, path)


_DENIAL_MARK = "_megafork_denial"


def _denial(error):
    setattr(error, _DENIAL_MARK, True)
    return error


def _hook(event, args, _watched=None, _bridge_ref=None, _check_fn=None):
    """PEP 578 entry point with bound watched-set and recursion guard."""
    if _watched is None:
        _watched = _WATCHED
    if event not in _watched:
        return
    if _bridge_ref is None:
        _bridge_ref = _current_bridge()
    if _check_fn is None:
        _check_fn = _check
    if getattr(_local, "busy", False):
        return
    _local.busy = True
    try:
        _check_fn(event, args, _bridge_ref)
    except BaseException as e:
        if getattr(e, _DENIAL_MARK, False) or isinstance(e, PermissionError):
            raise
    finally:
        _local.busy = False


def _network_detail(event, args) -> Optional[str]:
    if event in ("socket.connect", "socket.bind", "socket.sendto"):
        address = _arg(args, 1)
        if isinstance(address, tuple) and len(address) >= 2:
            return "%s:%s" % (address[0], address[1])
        return _as_text(address)
    return _as_text(_arg(args, 0))


def _deny_network(bridge, plugin_id: str, event: str, what: str, detail: Optional[str]):
    log_denial = getattr(bridge, "log_denial", None)
    if callable(log_denial):
        log_denial(plugin_id, event, what)
    message = (
        "plugin %r is not allowed to reach the network: grant it the "
        "'network' permission on the plugin's screen" % plugin_id
    )
    if event in ("socket.getaddrinfo", "socket.gethostbyname", "socket.gethostbyaddr"):
        socket_module = sys.modules.get("socket")
        error = getattr(socket_module, "gaierror", None) if socket_module else None
        if error is not None:
            raise _denial(error(-2, message))
    raise _denial(ConnectionRefusedError(message))


def _require_or_raise(bridge, perm: str, what: str, detail: Optional[str], plugin_id: str):
    req = getattr(bridge, "require_permission", None)
    if callable(req):
        req(perm, what, detail=detail, plugin_id=plugin_id)
    where = what if detail is None else f"{what} ({detail})"
    raise _denial(PermissionError(
        f"plugin {plugin_id!r} is not allowed to {where}: missing the {perm!r} permission."
    ))


def _adopt_executed_code(args, plugin_id, bridge):
    path = getattr(_arg(args, 0), "co_filename", None)
    if not isinstance(path, str) or not path or path.startswith("<"):
        return
    if _is_runtime_file(path):
        return
    try:
        resolver = getattr(bridge, "_resolve_owner", None)
        reg = getattr(bridge, "_register_owner", None)
        if callable(resolver) and callable(reg):
            if resolver(path) is None and os.path.isfile(path):
                reg(path, plugin_id)
        elif _resolve_owner(path) is None and os.path.isfile(path):
            register_owner(path, plugin_id)
    except Exception:
        pass


def _foreign_code_owner(event, args, plugin_id, bridge):
    if bridge is None:
        return None
    try:
        if event == "compile":
            path = _arg(args, 1)
        else:
            path = getattr(_arg(args, 0), "co_filename", None)
        if not isinstance(path, str) or not path or path.startswith("<"):
            return None
        resolver = getattr(bridge, "_resolve_owner", None)
        owner = resolver(path) if callable(resolver) else None
        if owner is None:
            owner = _resolve_owner(path)
    except Exception:
        return None
    return owner if owner is not None and owner != plugin_id else None


def _bridge_owner(bridge) -> Optional[str]:
    if bridge is not None:
        fn = getattr(bridge, "plugin_frame_owner", None)
        if callable(fn):
            return fn()
    return plugin_frame_owner()


def _bridge_unsafe(bridge) -> bool:
    if bridge is None:
        return False
    fn = getattr(bridge, "unsafe_mode", None)
    if callable(fn):
        try:
            return bool(fn())
        except Exception:
            return False
    return False


def _bridge_has(bridge, perm: str, plugin_id: str) -> bool:
    if bridge is None:
        return False
    fn = getattr(bridge, "has_permission", None)
    if callable(fn):
        return bool(fn(perm, plugin_id))
    return False


def _check(event, args, bridge):
    if event == "object.__getattr__":
        name = _arg(args, 1)
        if name not in _FRAME_ATTRS:
            return

    plugin_id = _bridge_owner(bridge)
    if plugin_id is None:
        return

    if _bridge_unsafe(bridge):
        return

    if event == "exec":
        _adopt_executed_code(args, plugin_id, bridge)

    if event in ("compile", "exec"):
        victim = _foreign_code_owner(event, args, plugin_id, bridge)
        if victim is not None:
            _record(plugin_id, event, victim, False)
            raise _denial(PermissionError(
                f"plugin {plugin_id!r} cannot run code labelled as {victim!r}: "
                f"co_filename of another plugin"
            ))

    if event in _JOURNAL_ONLY:
        detail = _as_text(_arg(args, 0))
        _record(plugin_id, event, detail, True)
        return

    if event == "object.__getattr__":
        _record(plugin_id, event, _as_text(_arg(args, 1)), False)
        raise _denial(PermissionError(
            f"plugin {plugin_id!r} cannot read {_arg(args, 1)!r} of another frame: "
            f"frame introspection is never available to plugins"
        ))

    what = _DENY_ALWAYS.get(event)
    if what is not None:
        detail = _as_text(_arg(args, 0))
        _record(plugin_id, event, detail, False)
        log_denial = getattr(bridge, "log_denial", None)
        if callable(log_denial):
            log_denial(plugin_id, event, what)
        raise _denial(PermissionError(
            f"plugin {plugin_id!r} cannot {what}: this is never available to "
            f"plugins ({event})"
        ))

    perm_native = getattr(bridge, "PERM_NATIVE", PERM_NATIVE)
    what = _NATIVE.get(event)
    if what is not None:
        detail = _as_text(_arg(args, 0))
        if _is_runtime_file(detail):
            return
        allowed = _bridge_has(bridge, perm_native, plugin_id)
        _record(plugin_id, event, detail, allowed)
        if not allowed:
            _require_or_raise(bridge, perm_native, what, detail, plugin_id)
        return

    perm_network = getattr(bridge, "PERM_NETWORK", PERM_NETWORK)
    what = _NETWORK.get(event)
    if what is not None:
        detail = _network_detail(event, args)
        allowed = _bridge_has(bridge, perm_network, plugin_id)
        _record(plugin_id, event, detail, allowed)
        if not allowed:
            _deny_network(bridge, plugin_id, event, what, detail)
        return

    if event in _FILES or event in _DATABASE:
        _check_protected_write(event, args, plugin_id, bridge)

    perm_files = getattr(bridge, "PERM_FILES", PERM_FILES)
    if event in _DATABASE:
        path = _as_text(_arg(args, 0))
        if _is_own_file(plugin_id, path, bridge) or _is_runtime_file(path):
            return
        allowed = _bridge_has(bridge, perm_files, plugin_id)
        _record(plugin_id, event, path, allowed)
        if not allowed:
            _require_or_raise(bridge, perm_files, _DATABASE[event], path, plugin_id)
        return

    if event in _FILES:
        index = _FILES[event]
        indexes = index if isinstance(index, tuple) else (index,)
        ctx_state = getattr(bridge, "_context_state", _context_state)
        for one in indexes:
            path = _as_text(_arg(args, one)) if one is not None else None
            if path is None:
                continue
            if event == "open" and getattr(ctx_state, "open_checked", None) == path:
                continue
            if _is_own_file(plugin_id, path, bridge):
                continue
            if _is_runtime_file(path):
                continue
            allowed = _bridge_has(bridge, perm_files, plugin_id)
            _record(plugin_id, event, path, allowed)
            if allowed:
                return
            _require_or_raise(bridge, perm_files, _file_verb(event), path, plugin_id)
            return
        return


_SEALED_DIRS = ("shared_prefs", "databases", "files/chaquopy")
_PLUGIN_CODE_SUFFIXES = (".py", ".pyc", ".pyo", ".pyw", ".pth", ".so", ".plugin", ".eaf", ".elyx")
_PLUGIN_PRIVATE_DIRS = (".data", ".elyx_extracted", "elyx_local_libs")
_PLUGIN_ENGINE_DIRS = ("__pycache__", "shared_libs")

_WRITE_TARGETS = MappingProxyType({
    "os.remove": (0,),
    "os.rename": (0, 1),
    "os.rmdir": (0,),
    "os.mkdir": (0,),
    "os.chmod": (0,),
    "os.chown": (0,),
    "os.truncate": (0,),
    "os.link": (1,),
    "os.symlink": (1,),
    "os.utime": (0,),
    "shutil.copyfile": (1,),
    "shutil.copymode": (1,),
    "shutil.copystat": (1,),
    "shutil.copytree": (1,),
    "shutil.move": (0, 1),
    "shutil.rmtree": (0,),
    "shutil.unpack_archive": (1,),
    "sqlite3.connect": (0,),
    "sqlite3.connect/handle": (0,),
})

_DIR_FD_ARGS = MappingProxyType({
    "os.rename": (2, 3),
    "os.remove": (1,),
    "os.rmdir": (1,),
    "os.mkdir": (2,),
    "os.chmod": (2,),
    "os.chown": (3,),
    "os.link": (2, 3),
    "os.symlink": (2,),
    "os.utime": (3,),
})

_WRITE_FLAGS = (
    getattr(os, "O_WRONLY", 0)
    | getattr(os, "O_RDWR", 0)
    | getattr(os, "O_CREAT", 0)
    | getattr(os, "O_TRUNC", 0)
    | getattr(os, "O_APPEND", 0)
)

_storage_roots = None


def _storage_paths(bridge=None):
    global _storage_roots
    if _storage_roots is not None:
        return _storage_roots
    files_dir = None
    active_bridge = bridge if bridge is not None else _current_bridge()
    if active_bridge is not None:
        getter = getattr(active_bridge, "get_files_dir", None)
        if callable(getter):
            try:
                files_dir = getter()
            except Exception:
                files_dir = None
    if not files_dir:
        try:
            from file_utils import get_files_dir
            files_dir = get_files_dir()
        except Exception:
            files_dir = None
    if not files_dir:
        return (), None
    files_dir = os.path.realpath(files_dir)
    data_dir = os.path.dirname(files_dir)
    sealed = tuple(os.path.realpath(os.path.join(data_dir, name)) for name in _SEALED_DIRS)
    _storage_roots = (sealed, os.path.realpath(os.path.join(files_dir, "plugins")))
    return _storage_roots


def _within(target: str, root: str) -> bool:
    return target == root or target.startswith(root + os.sep)


def _protected_reason(plugin_id: str, path: str, bridge=None) -> Optional[str]:
    try:
        target = os.path.realpath(path)
    except Exception:
        return None
    sealed, plugins_dir = _storage_paths(bridge)
    for root in sealed:
        if _within(target, root):
            return "app settings and databases"
    if plugins_dir is None or not _within(target, plugins_dir) or target == plugins_dir:
        return None
    parts = os.path.relpath(target, plugins_dir).split(os.sep)
    if target.lower().endswith(_PLUGIN_CODE_SUFFIXES):
        return "plugin code"
    if parts[0] in _PLUGIN_ENGINE_DIRS:
        return "plugin engine files"
    if parts[0] in _PLUGIN_PRIVATE_DIRS and (len(parts) < 2 or parts[1] != plugin_id):
        return "data of other plugins"
    return None


def _fd_path(fd) -> Optional[str]:
    if type(fd) is not int or fd < 0:
        return None
    try:
        return os.readlink(f"/proc/self/fd/{fd}")
    except Exception:
        return None


def _write_targets(event, args):
    if event == "open":
        path = _as_text(_arg(args, 0))
        if path is None:
            return ()
        mode = _arg(args, 1)
        flags = _arg(args, 2)
        writes = (
            (isinstance(mode, str) and any(c in mode for c in "wax+"))
            or (type(flags) is int and bool(flags & _WRITE_FLAGS))
        )
        if writes:
            return (path,)
        return (path,) if os.path.isdir(path) else ()
    targets = []
    for index in _WRITE_TARGETS.get(event, ()):
        path = _as_text(_arg(args, index))
        if path is not None:
            targets.append(path)
    for index in _DIR_FD_ARGS.get(event, ()):
        directory = _fd_path(_arg(args, index))
        if directory is not None:
            targets.append(directory)
    return targets


_extraction = (None, None, ())


def _capture_extraction() -> None:
    global _extraction
    try:
        importer = sys.modules["java.android.importer"]
        zips = []
        for finder in list(sys.path_importer_cache.values()):
            if isinstance(finder, importer.AssetFinder):
                for archive in finder.zip_files:
                    if not any(archive is known for known in zips):
                        zips.append(archive)
        _extraction = (
            os.path.realpath(importer.ASSET_PREFIX),
            importer.AssetZipFile.extract_if_changed.__code__,
            tuple(zips),
        )
    except Exception:
        _extraction = (None, None, ())


def _runtime_extraction(path: str, bridge) -> bool:
    root, code, zips = _extraction
    if root is None:
        return False
    try:
        target = os.path.realpath(path)
    except Exception:
        return False
    if not _within(target, root):
        return False
    owner_fn = getattr(bridge, "_owner_of_frame", _owner_of_frame)
    frame = sys._getframe(1)
    while frame is not None:
        if frame.f_code is code:
            archive = frame.f_locals.get("self")
            return any(archive is known for known in zips)
        if owner_fn(frame) is not None:
            return False
        frame = frame.f_back
    return False


def _check_protected_write(event, args, plugin_id, bridge) -> None:
    ctx_state = getattr(bridge, "_context_state", _context_state)
    perm_hooks = getattr(bridge, "PERM_HOOKS", PERM_HOOKS)
    for path in _write_targets(event, args):
        reason = _protected_reason(plugin_id, path, bridge)
        if reason is None:
            continue
        if _runtime_extraction(path, bridge):
            continue
        if getattr(ctx_state, "engine_write", False) or _bridge_has(bridge, perm_hooks, plugin_id):
            _record(plugin_id, event, path, True)
            return
        _record(plugin_id, event, path, False)
        log_denial = getattr(bridge, "log_denial", None)
        if callable(log_denial):
            log_denial(plugin_id, event, "modify " + reason)
        raise _denial(PermissionError(
            f"plugin {plugin_id!r} cannot modify {path!r}: {reason} are only "
            f"writable by trusted plugins"
        ))


def _file_verb(event: str) -> str:
    if event == "open":
        return "open a file"
    if event in ("os.listdir", "os.scandir", "glob.glob", "pathlib.Path.glob"):
        return "list a directory"
    return "modify files"


def _make_controller():
    """Encapsulate active/bridge/hook state in closure cells unreachable from module globals."""
    active = False
    bridge = None
    sys_hook_installed = False

    def current_bridge():
        return bridge

    def set_bridge_fn(new_bridge) -> None:
        nonlocal bridge
        if _bridge_owner(bridge) is not None or plugin_frame_owner() is not None:
            raise _denial(PermissionError("plugin code cannot replace audit_gate bridge"))
        global _storage_roots, _plugins_dir_cached
        _storage_roots = None
        _plugins_dir_cached = None
        bridge = new_bridge

    def install_fn(new_bridge=None) -> bool:
        nonlocal active, bridge, sys_hook_installed
        if (active and _bridge_owner(bridge) is not None) or plugin_frame_owner() is not None:
            if plugin_frame_owner() is not None and not active:
                raise _denial(PermissionError("plugin code cannot tamper with audit_gate install"))
            return True
        if new_bridge is None:
            new_bridge = _DefaultAndroidBridge()
        global _storage_roots, _plugins_dir_cached
        _storage_roots = None
        _plugins_dir_cached = None
        bridge = new_bridge
        active = True
        if sys_hook_installed:
            return True
        _capture_extraction()
        try:
            bound_watched = _WATCHED
            bound_hook = _hook
            bound_check = _check
            sys.addaudithook(
                lambda event, args: (
                    active
                    and event in bound_watched
                    and bound_hook(event, args, bound_watched, bridge, bound_check)
                )
            )
            sys_hook_installed = True
        except Exception as e:
            print(f"[megafork:audit_gate] install failed: {e}", file=sys.stderr)
            return False
        return True

    def uninstall_fn() -> None:
        nonlocal active, bridge
        if _bridge_owner(bridge) is not None or plugin_frame_owner() is not None:
            raise _denial(PermissionError("plugin code cannot uninstall audit_gate"))
        global _storage_roots, _plugins_dir_cached
        active = False
        bridge = None
        _storage_roots = None
        _plugins_dir_cached = None

    return current_bridge, set_bridge_fn, install_fn, uninstall_fn


_current_bridge, set_bridge, install, uninstall = _make_controller()
del _make_controller
