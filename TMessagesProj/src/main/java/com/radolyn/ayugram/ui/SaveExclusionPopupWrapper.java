package com.radolyn.ayugram.ui;

import android.content.Context;

import com.radolyn.ayugram.messages.AyuSavePreferences;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.PopupSwipeBackLayout;

public class SaveExclusionPopupWrapper {

    public final ActionBarPopupWindow.ActionBarPopupWindowLayout windowLayout;
    private final long dialogId;
    private final ActionBarMenuSubItem deletedItem;
    private final ActionBarMenuSubItem editedItem;

    public SaveExclusionPopupWrapper(Context context, PopupSwipeBackLayout swipeBackLayout, long dialogId, Theme.ResourcesProvider resourcesProvider) {
        this.dialogId = dialogId;
        windowLayout = new ActionBarPopupWindow.ActionBarPopupWindowLayout(context, R.drawable.popup_fixed_alert4, resourcesProvider);
        windowLayout.setFitItems(true);

        if (swipeBackLayout != null) {
            ActionBarMenuSubItem backItem = new ActionBarMenuSubItem(context, true, false, resourcesProvider);
            backItem.setTextAndIcon(LocaleController.getString(R.string.Back), R.drawable.msg_arrow_back);
            backItem.setOnClickListener(v -> swipeBackLayout.closeForeground());
            windowLayout.addView(backItem);
            windowLayout.addView(new ActionBarPopupWindow.GapView(context, resourcesProvider));
        }

        deletedItem = new ActionBarMenuSubItem(context, true, false, false, resourcesProvider);
        deletedItem.setTextAndIcon(LocaleController.getString(R.string.AyuExcludeSaveDeleted), R.drawable.msg_delete);
        deletedItem.setOnClickListener(v -> {
            boolean next = !AyuSavePreferences.getSaveDeletedExclusion(this.dialogId);
            AyuSavePreferences.setSaveDeletedExclusion(this.dialogId, next);
            updateItems();
        });
        windowLayout.addView(deletedItem);

        editedItem = new ActionBarMenuSubItem(context, true, false, true, resourcesProvider);
        editedItem.setTextAndIcon(LocaleController.getString(R.string.AyuExcludeSaveEdited), R.drawable.msg_edit);
        editedItem.setOnClickListener(v -> {
            boolean next = !AyuSavePreferences.getSaveEditedExclusion(this.dialogId);
            AyuSavePreferences.setSaveEditedExclusion(this.dialogId, next);
            updateItems();
        });
        windowLayout.addView(editedItem);

        updateItems();
    }

    public void updateItems() {
        deletedItem.setChecked(AyuSavePreferences.getSaveDeletedExclusion(dialogId));
        editedItem.setChecked(AyuSavePreferences.getSaveEditedExclusion(dialogId));
    }
}
