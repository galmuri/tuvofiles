package me.zhanghai.android.files.tabs

import android.graphics.Canvas
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.navigation.ContinueReadingItem
import me.zhanghai.android.files.navigation.NavigationListAdapter

/** Moves bookmark rows up and down, only among the other bookmarks. */
class BookmarkDragCallback(
    private val adapter: NavigationListAdapter,
    private val onSwipedAway: (ContinueReadingItem) -> Unit,
    private val onDropped: () -> Unit
) : ItemTouchHelper.Callback() {
    // Dragging is started by the long click listener of the row.
    override fun isLongPressDragEnabled(): Boolean = false

    // Only the "continue reading" rows can be swiped, to the right, to be removed.
    override fun isItemViewSwipeEnabled(): Boolean = true

    override fun getMovementFlags(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder
    ): Int {
        val dragFlags = if (adapter.isBookmarkViewType(viewHolder.itemViewType)) {
            ItemTouchHelper.UP or ItemTouchHelper.DOWN
        } else {
            0
        }
        val swipeFlags =
            // A pinned one stays; it is not swiped away by mistake.
            if ((adapter.getNavigationItem(viewHolder.bindingAdapterPosition)
                    as? ContinueReadingItem)?.isPinned == false) {
                ItemTouchHelper.RIGHT
            } else {
                0
            }
        return makeMovementFlags(dragFlags, swipeFlags)
    }

    override fun canDropOver(
        recyclerView: RecyclerView,
        current: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder
    ): Boolean = adapter.isBookmarkViewType(target.itemViewType)

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder
    ): Boolean {
        val fromPosition = viewHolder.bindingAdapterPosition
        val toPosition = target.bindingAdapterPosition
        if (fromPosition == RecyclerView.NO_POSITION || toPosition == RecyclerView.NO_POSITION) {
            return false
        }
        adapter.move(fromPosition, toPosition)
        return true
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val item = adapter.getNavigationItem(viewHolder.bindingAdapterPosition)
        if (item is ContinueReadingItem) {
            onSwipedAway(item)
        }
    }

    override fun onChildDraw(
        c: Canvas,
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        dX: Float,
        dY: Float,
        actionState: Int,
        isCurrentlyActive: Boolean
    ) {
        if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
            if (dX > 0f) {
                SwipeDeleteBackground.draw(c, recyclerView, viewHolder.itemView, dX)
            }
            super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            return
        }
        // Keep the dragged row inside the bookmarks.
        var minY = -Float.MAX_VALUE
        var maxY = Float.MAX_VALUE
        val view = viewHolder.itemView
        for (index in 0 until recyclerView.childCount) {
            val child = recyclerView.getChildAt(index)
            val holder = recyclerView.getChildViewHolder(child)
            val position = holder.bindingAdapterPosition
            if (position == RecyclerView.NO_POSITION ||
                !adapter.isBookmarkViewType(holder.itemViewType)) {
                continue
            }
            val isFirst = position == 0 ||
                !adapter.isBookmarkViewType(adapter.getItemViewType(position - 1))
            val isLast = position == adapter.itemCount - 1 ||
                !adapter.isBookmarkViewType(adapter.getItemViewType(position + 1))
            if (isFirst) {
                minY = (child.top - view.top).toFloat()
            }
            if (isLast) {
                maxY = (child.top - view.top).toFloat()
            }
        }
        super.onChildDraw(
            c, recyclerView, viewHolder, dX, dY.coerceIn(minY, maxOf(minY, maxY)), actionState,
            isCurrentlyActive
        )
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)

        // The list may be in the middle of a layout, so save the order afterwards.
        recyclerView.post(onDropped)
    }
}
