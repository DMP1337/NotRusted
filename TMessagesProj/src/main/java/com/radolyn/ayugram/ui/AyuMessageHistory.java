package com.radolyn.ayugram.ui;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.radolyn.ayugram.database.entities.EditedMessage;
import com.radolyn.ayugram.messages.AyuMessagesController;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.TextDetailCell;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.EmptyTextProgressView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;

import java.util.ArrayList;
import java.util.List;

public class AyuMessageHistory extends BaseFragment {

    private final long dialogId;
    private final int messageId;
    private final List<EditedMessage> revisions = new ArrayList<>();
    private RecyclerListView listView;
    private EmptyTextProgressView emptyView;
    private Adapter adapter;

    public AyuMessageHistory(MessageObject messageObject) {
        this.dialogId = messageObject != null ? messageObject.getDialogId() : 0L;
        this.messageId = messageObject != null ? messageObject.getId() : 0;
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle(LocaleController.getString(R.string.EditsHistoryMenuText));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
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
            if (position < 0 || position >= revisions.size()) {
                return;
            }
            String text = revisions.get(position).text;
            if (!TextUtils.isEmpty(text) && AndroidUtilities.addToClipboard(text)) {
                BulletinFactory.of(AyuMessageHistory.this).createCopyBulletin(LocaleController.getString(R.string.TextCopied)).show();
            }
        });
        frameLayout.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = frameLayout;
        loadRevisions();
        return fragmentView;
    }

    private void loadRevisions() {
        long userId = UserConfig.getInstance(currentAccount).getClientUserId();
        Utilities.globalQueue.postRunnable(() -> {
            List<EditedMessage> loaded = AyuMessagesController.getInstance().getRevisions(userId, dialogId, messageId);
            AndroidUtilities.runOnUIThread(() -> {
                if (isFinished || fragmentView == null) {
                    return;
                }
                revisions.clear();
                if (loaded != null) {
                    revisions.addAll(loaded);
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
            EditedMessage msg = revisions.get(position);
            TextDetailCell cell = (TextDetailCell) holder.itemView;
            String title = !TextUtils.isEmpty(msg.text)
                    ? msg.text
                    : (!TextUtils.isEmpty(msg.mediaPath) ? LocaleController.getString(R.string.AyuAttachMedia) : LocaleController.getString(R.string.AyuEmptyMessage));
            String dateStr = LocaleController.formatDateAudio(msg.entityCreateDate, true);
            cell.setTextAndValue(title, dateStr, position < revisions.size() - 1);
        }

        @Override
        public int getItemCount() {
            return revisions.size();
        }
    }
}
