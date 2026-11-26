package com.radolyn.ayugram.ui;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.radolyn.ayugram.database.entities.DeletedMessageFull;
import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextDetailCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

public class AyuViewDeleted extends BaseFragment {

    private static final int MENU_CLEAR = 1;

    private final long dialogId;
    private final List<DeletedMessageFull> items = new ArrayList<>();
    private RecyclerListView listView;
    private EmptyTextProgressView emptyView;
    private Adapter adapter;

    public AyuViewDeleted(long dialogId) {
        this.dialogId = dialogId;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.ViewDeleted));
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(MENU_CLEAR, R.drawable.msg_delete);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == MENU_CLEAR) {
                    confirmClearChat();
                }
            }
        });

        FrameLayout frameLayout = new FrameLayout(context);
        frameLayout.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        emptyView = new EmptyTextProgressView(context);
        emptyView.setText(LocaleController.getString(R.string.NoResult));
        emptyView.showProgress();
        frameLayout.addView(emptyView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        listView = new RecyclerListView(context);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setEmptyView(emptyView);
        listView.setAdapter(adapter = new Adapter(context));
        listView.setOnItemClickListener((view, position) -> {
            if (position < 0 || position >= items.size()) {
                return;
            }
            DeletedMessageFull full = items.get(position);
            String text = full.message != null ? full.message.text : null;
            if (!TextUtils.isEmpty(text) && AndroidUtilities.addToClipboard(text)) {
                BulletinFactory.of(AyuViewDeleted.this).createCopyBulletin(LocaleController.getString(R.string.TextCopied)).show();
            }
        });
        frameLayout.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = frameLayout;
        loadDeleted();
        return fragmentView;
    }

    private void confirmClearChat() {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog dialog = new AlertDialog.Builder(getParentActivity(), resourceProvider)
                .setTitle(LocaleController.getString(R.string.ClearDeleted))
                .setMessage(LocaleController.getString(R.string.AyuClearDeletedChatConfirm))
                .setPositiveButton(LocaleController.getString(R.string.Delete), (d, w) ->
                        Utilities.globalQueue.postRunnable(() ->
                                AyuMessagesController.getInstance().deleteCurrent(dialogId, 0L, () ->
                                        AndroidUtilities.runOnUIThread(() -> {
                                            if (!isFinished && fragmentView != null) {
                                                items.clear();
                                                if (adapter != null) {
                                                    adapter.notifyDataSetChanged();
                                                }
                                            }
                                        })
                                )
                        )
                )
                .setNegativeButton(LocaleController.getString(R.string.Cancel), null)
                .create();
        showDialog(dialog);
    }

    private void loadDeleted() {
        long userId = UserConfig.getInstance(currentAccount).getClientUserId();
        Utilities.globalQueue.postRunnable(() -> {
            List<DeletedMessageFull> loaded = AyuMessagesController.getInstance().getLatestMessages(userId, dialogId, 200);
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || fragmentView == null) {
                    return;
                }
                items.clear();
                if (loaded != null) {
                    items.addAll(loaded);
                }
                emptyView.showTextView();
                if (adapter != null) {
                    adapter.notifyDataSetChanged();
                }
            });
        });
    }

    private class Adapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        Adapter(Context context) {
            this.context = context;
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            TextDetailCell cell = new TextDetailCell(context, resourceProvider, true, false);
            cell.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            return new RecyclerListView.Holder(cell);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            DeletedMessageFull full = items.get(position);
            TextDetailCell cell = (TextDetailCell) holder.itemView;
            String title = full.message != null && !TextUtils.isEmpty(full.message.text)
                    ? full.message.text
                    : (full.message != null && !TextUtils.isEmpty(full.message.mediaPath)
                    ? LocaleController.getString(R.string.AyuAttachMedia)
                    : LocaleController.getString(R.string.AyuEmptyMessage));
            String dateStr = full.message != null ? LocaleController.formatDateAudio(full.message.date, true) : "";
            cell.setTextAndValue(title, dateStr, position < items.size() - 1);
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}
