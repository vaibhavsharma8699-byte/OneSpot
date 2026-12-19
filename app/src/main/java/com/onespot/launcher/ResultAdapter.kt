package com.onespot.launcher

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.onespot.launcher.databinding.ItemGridActionBinding
import com.onespot.launcher.databinding.ItemGridAppBinding
import com.onespot.launcher.databinding.ItemGridContactBinding
import com.onespot.launcher.databinding.ItemGridFileBinding
import com.onespot.launcher.databinding.ItemInstantAnswerBinding
import com.onespot.launcher.databinding.ItemPlatformPromptBinding
import com.onespot.launcher.databinding.ItemSectionHeaderBinding
import com.onespot.launcher.databinding.ItemWebQueryBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ResultAdapter(
    private val onClick: (SearchItem) -> Unit,
    private val onLongClick: (SearchItem) -> Unit
) : ListAdapter<SearchItem, RecyclerView.ViewHolder>(Diff) {

    companion object {
        const val TYPE_HEADER = 0
        const val TYPE_APP = 1
        const val TYPE_CONTACT = 2
        const val TYPE_ACTION = 3
        const val TYPE_INSTANT = 4
        const val TYPE_WEB = 5
        const val TYPE_FILE = 6
        const val TYPE_PLATFORM = 7
    }

    private val thumbScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val appIconCache = HashMap<String, android.graphics.drawable.Drawable?>()

    var surfaceStyle: SurfaceStyle = SurfaceStyle.LIQUID_GLASS

    object Diff : DiffUtil.ItemCallback<SearchItem>() {
        override fun areItemsTheSame(a: SearchItem, b: SearchItem) = a.id == b.id
        override fun areContentsTheSame(a: SearchItem, b: SearchItem): Boolean {
            if (a.title != b.title || a.subtitle != b.subtitle) return false
            if (a is SearchItem.OneUiAction && b is SearchItem.OneUiAction) {
                return a.isActive == b.isActive
            }
            return true
        }
    }

    class HeaderVH(val b: ItemSectionHeaderBinding) : RecyclerView.ViewHolder(b.root)
    class AppVH(val b: ItemGridAppBinding) : RecyclerView.ViewHolder(b.root)
    class ContactVH(val b: ItemGridContactBinding) : RecyclerView.ViewHolder(b.root)
    class ActionVH(val b: ItemGridActionBinding) : RecyclerView.ViewHolder(b.root)
    class InstantVH(val b: ItemInstantAnswerBinding) : RecyclerView.ViewHolder(b.root)
    class WebVH(val b: ItemWebQueryBinding) : RecyclerView.ViewHolder(b.root)
    class FileVH(val b: ItemGridFileBinding) : RecyclerView.ViewHolder(b.root)
    class PlatformVH(val b: ItemPlatformPromptBinding) : RecyclerView.ViewHolder(b.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is SearchItem.SectionHeader -> TYPE_HEADER
        is SearchItem.AppItem -> TYPE_APP
        is SearchItem.ContactItem -> TYPE_CONTACT
        is SearchItem.OneUiAction -> TYPE_ACTION
        is SearchItem.InstantAnswer -> TYPE_INSTANT
        is SearchItem.WebQueryItem -> TYPE_WEB
        is SearchItem.FileItem -> TYPE_FILE
        is SearchItem.PlatformPrompt -> TYPE_PLATFORM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderVH(ItemSectionHeaderBinding.inflate(inflater, parent, false))
            TYPE_APP -> AppVH(ItemGridAppBinding.inflate(inflater, parent, false))
            TYPE_CONTACT -> ContactVH(ItemGridContactBinding.inflate(inflater, parent, false))
            TYPE_ACTION -> ActionVH(ItemGridActionBinding.inflate(inflater, parent, false))
            TYPE_WEB -> WebVH(ItemWebQueryBinding.inflate(inflater, parent, false))
            TYPE_FILE -> FileVH(ItemGridFileBinding.inflate(inflater, parent, false))
            TYPE_PLATFORM -> PlatformVH(ItemPlatformPromptBinding.inflate(inflater, parent, false))
            else -> InstantVH(ItemInstantAnswerBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val tileBg = if (surfaceStyle == SurfaceStyle.SOLID_ONEUI) {
            R.drawable.bg_solid_tile
        } else {
            R.drawable.bg_glass_tile
        }
        val pillBg = if (surfaceStyle == SurfaceStyle.SOLID_ONEUI) {
            R.drawable.bg_solid_pill
        } else {
            R.drawable.bg_glass_pill
        }

        when (val item = getItem(position)) {
            is SearchItem.SectionHeader -> {
                (holder as HeaderVH).b.tvSectionHeader.text = item.label
            }
            is SearchItem.AppItem -> {
                val b = (holder as AppVH).b
                b.ivAppIcon.setImageDrawable(item.icon)
                b.ivAppIcon.contentDescription = item.label
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.ContactItem -> {
                val b = (holder as ContactVH).b
                b.contactTileRoot.setBackgroundResource(tileBg)
                val initial = item.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "#"
                b.tvAvatar.text = if (item.isStarred) "★" else initial
                b.tvContactName.text = item.name
                b.tvContactNumber.text = item.number
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.OneUiAction -> {
                val b = (holder as ActionVH).b
                b.ivActionIcon.setImageResource(item.iconRes)
                b.tvActionTitle.text = item.title
                if (item.isActive) {
                    b.actionTileRoot.setBackgroundResource(R.drawable.bg_action_tile_on)
                    b.ivActionIcon.setBackgroundResource(R.drawable.bg_gradient_squircle)
                    b.ivActionIcon.setColorFilter(Color.WHITE)
                    b.tvActionSub.text = "On"
                    b.tvActionSub.setTextColor(Color.parseColor("#24C8FF"))
                } else {
                    b.actionTileRoot.setBackgroundResource(tileBg)
                    b.ivActionIcon.setBackgroundResource(R.drawable.bg_slate_squircle)
                    b.ivActionIcon.setColorFilter(Color.parseColor("#8A99B8"))
                    b.tvActionSub.text = "Off"
                    b.tvActionSub.setTextColor(Color.parseColor("#7D8CAE"))
                }
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.InstantAnswer -> {
                val b = (holder as InstantVH).b
                b.instantRoot.setBackgroundResource(pillBg)
                b.tvInstantResult.text = item.result
                b.tvInstantExpr.text = item.expression
                if (item.dialNumber != null) {
                    b.ivInstantIcon.setImageResource(R.drawable.ic_call)
                    b.tvInstantBadge.text = "CALL"
                } else {
                    b.ivInstantIcon.setImageResource(R.drawable.ic_calc)
                    b.tvInstantBadge.text = "COPY"
                }
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.WebQueryItem -> {
                val b = (holder as WebVH).b
                b.webQueryRoot.setBackgroundResource(tileBg)
                b.tvWebQueryTitle.text = item.title
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.FileItem -> {
                val b = (holder as FileVH).b
                b.fileTileRoot.setBackgroundResource(tileBg)
                b.tvFileName.text = item.file.name
                b.tvFileMeta.text = item.file.formattedMeta

                val cached = FileIndexer.getCachedThumbnail(item.file.id)
                b.ivFileThumb.tag = item.file.id
                if (cached != null) {
                    b.ivFileThumb.setPadding(0, 0, 0, 0)
                    b.ivFileThumb.clearColorFilter()
                    b.ivFileThumb.setImageBitmap(cached)
                } else {
                    val pad = (8 * b.root.resources.displayMetrics.density).toInt()
                    b.ivFileThumb.setPadding(pad, pad, pad, pad)
                    b.ivFileThumb.setColorFilter(Color.WHITE)
                    b.ivFileThumb.setImageResource(
                        if (item.file.isImageOrVideo) R.drawable.ic_image else R.drawable.ic_file
                    )
                    if (item.file.isImageOrVideo) {
                        val ctx = b.root.context.applicationContext
                        thumbScope.launch {
                            val bmp = FileIndexer.loadThumbnail(ctx, item.file)
                            if (bmp != null && b.ivFileThumb.tag == item.file.id) {
                                b.ivFileThumb.setPadding(0, 0, 0, 0)
                                b.ivFileThumb.clearColorFilter()
                                b.ivFileThumb.setImageBitmap(bmp)
                            }
                        }
                    }
                }
                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener {
                    onLongClick(item)
                    true
                }
            }
            is SearchItem.PlatformPrompt -> {
                val b = (holder as PlatformVH).b
                b.platformTileRoot.setBackgroundResource(tileBg)
                b.tvPlatformTitle.text = item.title
                b.tvPlatformSub.text = item.subtitle
                b.tvPlatformBadge.text = item.badge

                val (pkg, fallbackRes) = when (item.kind) {
                    SearchPlatformKind.PLAY_STORE -> "com.android.vending" to R.drawable.ic_play_store
                    SearchPlatformKind.YOUTUBE -> "com.google.android.youtube" to R.drawable.ic_youtube
                    SearchPlatformKind.MAPS -> "com.google.android.apps.maps" to R.drawable.ic_maps
                    SearchPlatformKind.SAVE_CONTACT -> "com.samsung.android.app.contacts" to R.drawable.ic_call
                }

                val pm = b.root.context.packageManager
                val iconDrawable = appIconCache.getOrPut(pkg) {
                    runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                }
                if (iconDrawable != null) {
                    b.ivPlatformIcon.setPadding(0, 0, 0, 0)
                    b.ivPlatformIcon.clearColorFilter()
                    b.ivPlatformIcon.background = null
                    b.ivPlatformIcon.setImageDrawable(iconDrawable)
                } else {
                    val pad = (7 * b.root.resources.displayMetrics.density).toInt()
                    b.ivPlatformIcon.setPadding(pad, pad, pad, pad)
                    b.ivPlatformIcon.setBackgroundResource(R.drawable.bg_gradient_squircle)
                    b.ivPlatformIcon.setColorFilter(Color.WHITE)
                    b.ivPlatformIcon.setImageResource(fallbackRes)
                }

                b.root.setOnClickListener { onClick(item) }
                b.root.setOnLongClickListener { false }
            }
        }
    }
}
