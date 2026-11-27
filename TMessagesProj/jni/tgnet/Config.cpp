/*
 * This is the source code of tgnet library v. 1.1
 * It is licensed under GNU GPL v. 2 or later.
 * You should have received a copy of the license in this archive (see LICENSE).
 *
 * Copyright Nikolai Kudashov, 2015-2018.
 */

#include <cstring>
#include "Config.h"
#include "ConnectionsManager.h"
#include "FileLog.h"
#include "BuffersStorage.h"

extern "C" {
int32_t notrusted_config_recover_backup(const char *config_path, const char *backup_path);
int32_t notrusted_config_read(const char *config_path, uint8_t **out_data, uint32_t *out_len);
void notrusted_config_free(uint8_t *ptr, uint32_t len);
int32_t notrusted_config_write(const char *config_path, const char *backup_path, const uint8_t *data, uint32_t len);
}

Config::Config(int32_t instance, std::string fileName) {
    instanceNum = instance;
    configPath = ConnectionsManager::getInstance(instanceNum).currentConfigPath + fileName;
    backupPath = configPath + ".bak";
    if (notrusted_config_recover_backup(configPath.c_str(), backupPath.c_str())) {
        if (LOGS_ENABLED) DEBUG_D("Config(%p, %s) backup file restored %s", this, configPath.c_str(), backupPath.c_str());
    }
}

NativeByteBuffer *Config::readConfig() {
    uint8_t *data = nullptr;
    uint32_t size = 0;
    if (!notrusted_config_read(configPath.c_str(), &data, &size) || data == nullptr || size == 0) {
        return nullptr;
    }
    NativeByteBuffer *buffer = BuffersStorage::getInstance().getFreeBuffer(size);
    if (buffer != nullptr) {
        memcpy(buffer->bytes(), data, size);
    }
    notrusted_config_free(data, size);
    return buffer;
}

void Config::writeConfig(NativeByteBuffer *buffer) {
    if (buffer == nullptr) {
        return;
    }
    if (LOGS_ENABLED) DEBUG_D("Config(%p, %s) start write config", this, configPath.c_str());
    uint32_t size = buffer->position();
    if (notrusted_config_write(configPath.c_str(), backupPath.c_str(), buffer->bytes(), size)) {
        if (LOGS_ENABLED) DEBUG_D("Config(%p, %s) config write ok", this, configPath.c_str());
    } else {
        if (LOGS_ENABLED) DEBUG_E("Config(%p, %s) failed to write config", this, configPath.c_str());
    }
}
