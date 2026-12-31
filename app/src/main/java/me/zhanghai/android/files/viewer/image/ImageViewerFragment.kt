/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.chrisbanes.insetter.applySystemWindowInsetsToPadding
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ImageViewerFragmentBinding
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.runWithRemoteWrite
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.ui.DepthPageTransformer
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableListParceler
import me.zhanghai.android.files.util.ParcelableState
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.createSendImageIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.getState
import me.zhanghai.android.files.util.mediumAnimTime
import me.zhanghai.android.files.util.putState
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.image.edit.ImageEditActivity
import me.zhanghai.android.files.viewer.image.edit.removeImageMetadata
import me.zhanghai.android.systemuihelper.SystemUiHelper
import java.io.IOException

class ImageViewerFragment : Fragment(), ConfirmDeleteDialogFragment.Listener {
    private val args by args<Args>()
    private val argsPaths by lazy { args.intent.extraPathList }

    private lateinit var paths: MutableList<Path>

    private lateinit var binding: ImageViewerFragmentBinding

    private lateinit var systemUiHelper: SystemUiHelper

    private lateinit var adapter: ImageViewerAdapter

    /** The seconds each picture of the running slideshow is shown, or 0 without a slideshow. */
    private var slideshowSeconds = 0
    private var slideshowJob: Job? = null

    private val slideshowBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            stopSlideshow()
        }
    }

    private val editLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val path = result.data?.extraPath
            if (result.resultCode == Activity.RESULT_OK && path != null) {
                showSaved(path)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        paths = (savedInstanceState?.getState<State>()?.paths ?: argsPaths).toMutableList()
        slideshowSeconds = savedInstanceState?.getInt(KEY_SLIDESHOW_SECONDS) ?: 0

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        ImageViewerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        if (paths.isEmpty()) {
            // TODO: Show a toast.
            finish()
            return
        }

        val activity = activity as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        activity.supportActionBar!!.setDisplayShowTitleEnabled(false)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // Our app bar will draw the status bar background.
        activity.window.statusBarColor = Color.TRANSPARENT
        binding.appBarLayout.applySystemWindowInsetsToPadding(left = true, top = true, right = true)
        systemUiHelper = SystemUiHelper(
            activity, SystemUiHelper.LEVEL_IMMERSIVE, SystemUiHelper.FLAG_IMMERSIVE_STICKY
        ) { visible: Boolean ->
            binding.appBarLayout.animate()
                .alpha(if (visible) 1f else 0f)
                .translationY(if (visible) 0f else -binding.appBarLayout.bottom.toFloat())
                .setDuration(mediumAnimTime.toLong())
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        }
        // This will set up window flags.
        systemUiHelper.show()
        activity.onBackPressedDispatcher.addCallback(viewLifecycleOwner, slideshowBackCallback)
        adapter = ImageViewerAdapter(viewLifecycleOwner) {
            if (slideshowSeconds > 0) {
                stopSlideshow()
            } else {
                systemUiHelper.toggle()
            }
        }.apply {
            savedInstanceState?.getState<State>()?.let { state ->
                state.rotatedPaths.zip(state.degrees.asList()).toMap(rotations)
            }
            replace(paths)
        }
        binding.viewPager.apply {
            // 1 is the default for the old androidx.viewpager.widget.ViewPager.
            offscreenPageLimit = 1
            adapter = this@ImageViewerFragment.adapter
            // ViewPager saves its position and will restore it later.
            setCurrentItem(args.position, false)
            setPageTransformer(DepthPageTransformer)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    updateTitle()
                }

                override fun onPageScrollStateChanged(state: Int) {
                    // Turning pages by hand ends the slideshow.
                    if (state == ViewPager2.SCROLL_STATE_DRAGGING && slideshowSeconds > 0) {
                        stopSlideshow()
                    }
                }
            })
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)

        if (paths.isEmpty()) {
            // We did finish the activity in onActivityCreated(), however we will still be called
            // here before the activity is actually finished.
            return
        }

        updateTitle()
    }

    override fun onResume() {
        super.onResume()

        if (slideshowSeconds > 0) {
            runSlideshow()
        }
    }

    override fun onPause() {
        super.onPause()

        slideshowJob?.cancel()
        slideshowJob = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putInt(KEY_SLIDESHOW_SECONDS, slideshowSeconds)

        val rotations = if (this::adapter.isInitialized) adapter.rotations.toList() else emptyList()
        outState.putState(
            State(paths, rotations.map { it.first }, rotations.map { it.second }.toIntArray())
        )
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.image_viewer, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_edit -> {
                editLauncher.launch(
                    ImageEditActivity.createIntent(currentPath, adapter.rotations[currentPath] ?: 0)
                )
                true
            }
            R.id.action_remove_metadata -> {
                removeImageMetadata(currentPath) { showSaved(it) }
                true
            }
            R.id.action_rotate -> {
                rotate()
                true
            }
            R.id.action_info -> {
                showDetails()
                true
            }
            R.id.action_slideshow -> {
                chooseSlideshowInterval()
                true
            }
            R.id.action_print -> {
                printImage()
                true
            }
            R.id.action_delete -> {
                confirmDelete()
                true
            }
            R.id.action_share -> {
                share()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun chooseSlideshowInterval() {
        if (paths.size < 2) {
            showToast(R.string.image_slideshow_single)
            return
        }
        val items = SLIDESHOW_INTERVALS
            .map { getString(R.string.image_slideshow_seconds_format, it) }
            .toTypedArray<CharSequence>()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.image_slideshow_interval_title)
            .setItems(items) { _, which ->
                slideshowSeconds = SLIDESHOW_INTERVALS[which]
                showToast(R.string.image_slideshow_started)
                runSlideshow()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runSlideshow() {
        slideshowBackCallback.isEnabled = true
        binding.viewPager.keepScreenOn = true
        // The app bar has to be laid out to be moved off the screen.
        binding.root.doOnPreDraw {
            if (slideshowSeconds > 0) {
                systemUiHelper.hide()
            }
        }
        binding.root.invalidate()
        slideshowJob?.cancel()
        slideshowJob = viewLifecycleOwner.lifecycleScope.launch {
            while (paths.size > 1) {
                delay(slideshowSeconds * 1000L)
                val next = (binding.viewPager.currentItem + 1) % paths.size
                // Going back to the first picture would otherwise scroll past all of them.
                binding.viewPager.setCurrentItem(next, next != 0)
                if (next == 0) {
                    binding.viewPager.doOnPreDraw { binding.viewPager.requestTransform() }
                }
            }
        }
    }

    private fun stopSlideshow() {
        slideshowSeconds = 0
        slideshowJob?.cancel()
        slideshowJob = null
        slideshowBackCallback.isEnabled = false
        binding.viewPager.keepScreenOn = false
        systemUiHelper.show()
    }

    private fun rotate() {
        val recyclerView = binding.viewPager.getChildAt(0) as RecyclerView
        val holder = recyclerView.findViewHolderForAdapterPosition(binding.viewPager.currentItem)
            as? ImageViewerAdapter.ViewHolder ?: return
        adapter.rotate(currentPath, holder)
    }

    /** Shows a picture that was just written, after the current one if it is a new file. */
    private fun showSaved(path: Path) {
        val current = binding.viewPager.currentItem
        var index = paths.indexOf(path)
        if (index < 0) {
            index = (current + 1).coerceAtMost(paths.size)
            paths.add(index, path)
        }
        // The file now has the rotation in it, if any.
        adapter.rotations.remove(path)
        adapter.replace(paths)
        binding.viewPager.setCurrentItem(index, false)
        updateTitle()
        binding.viewPager.doOnPreDraw { binding.viewPager.requestTransform() }
    }

    private fun showDetails() {
        val path = currentPath
        val context = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val details = try {
                withContext(Dispatchers.IO) { path.loadImageDetails(context) }
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
                return@launch
            }
            val coordinates = try {
                withContext(Dispatchers.IO) { path.loadImageCoordinates() }
            } catch (e: Exception) {
                null
            }
            val builder = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.image_details_title)
                .setMessage(details)
                .setPositiveButton(android.R.string.ok, null)
            if (coordinates != null) {
                builder.setNeutralButton(R.string.image_details_map) { _, _ ->
                    showOnMap(coordinates[0], coordinates[1], path.fileName.toString())
                }
            }
            builder.show()
        }
    }

    /** Lets a map or navigation app show the place; whichever the person has can be chosen. */
    private fun showOnMap(latitude: Double, longitude: Double, label: String) {
        val place = "$latitude,$longitude"
        val intent = Intent(
            Intent.ACTION_VIEW,
            android.net.Uri.parse("geo:$place?q=" + android.net.Uri.encode("$place($label)"))
        )
        startActivitySafe(Intent.createChooser(intent, getString(R.string.image_details_map)))
    }

    private fun printImage() {
        val path = currentPath
        val activity = requireActivity()
        val degrees = adapter.rotations[path] ?: 0
        showToast(R.string.image_print_preparing)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val drawable = ImagePrinter.load(activity, path)
                ImagePrinter.print(activity, path.fileName.toString(), drawable, degrees)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            }
        }
    }

    private fun confirmDelete() {
        val path = currentPath
        runWithRemoteWrite(listOf(path)) { ConfirmDeleteDialogFragment.show(path, this) }
    }

    override fun delete(path: Path) {
        // The screen may have gone off while the question was shown.
        runWithRemoteWrite(listOf(path)) { deleteNow(path) }
    }

    private fun deleteNow(path: Path) {
        if (RemoteGuard.getServerKey(path) != null) {
            // A server can't be talked to on the main thread.
            val grant = RemoteGuard.currentGrant()
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        RemoteGuard.withGrant(grant) { path.delete() }
                    }
                } catch (e: IOException) {
                    e.printStackTrace()
                    showToast(e.toString())
                    return@launch
                }
                onDeleted(path)
            }
            return
        }
        if (Settings.TRASH_ENABLED.valueCompat && Trash.canMove(path)) {
            if (!Trash.move(path.toFile())) {
                showToast(getString(R.string.trash_move_failed_format, 1))
                return
            }
        } else {
            try {
                path.delete()
            } catch (e: IOException) {
                e.printStackTrace()
                showToast(e.toString())
                return
            }
        }
        onDeleted(path)
    }

    private fun onDeleted(path: Path) {
        paths.removeAll(listOf(path))
        if (paths.isEmpty()) {
            finish()
            return
        }
        adapter.replace(paths)
        // ViewPager only asynchronously sets current item to 0, which isn't a desirable behavior
        // for us and will make updateTitle() crash for index out of bounds.
        if (binding.viewPager.currentItem > paths.lastIndex) {
            binding.viewPager.currentItem = paths.lastIndex
        }
        updateTitle()
        // Work around blank screen due to ViewPager2.PageTransformer not being called (and thus the
        // next item keeps its 0 alpha) when we have offscreenPageLimit = 1.
        binding.viewPager.doOnPreDraw { binding.viewPager.requestTransform() }
    }

    private fun updateTitle() {
        val path = currentPath
        requireActivity().title = path.fileName.toString()
        val size = paths.size
        binding.toolbar.subtitle = if (size > 1) {
            getString(
                R.string.image_viewer_subtitle_format, binding.viewPager.currentItem + 1, size
            )
        } else {
            null
        }
    }

    private fun share() {
        val path = currentPath
        val intent = path.fileProviderUri.createSendImageIntent()
            .apply { extraPath = path }
            .withChooser()
        startActivitySafe(intent)
    }

    private val currentPath: Path
        get() = paths[binding.viewPager.currentItem]

    companion object {
        private const val KEY_SLIDESHOW_SECONDS = "slideshow_seconds"

        private val SLIDESHOW_INTERVALS = intArrayOf(3, 5, 10, 20)
    }

    @Parcelize
    class Args(val intent: Intent, val position: Int) : ParcelableArgs

    @Parcelize
    private class State(
        val paths: @WriteWith<ParcelableListParceler> List<Path>,
        val rotatedPaths: @WriteWith<ParcelableListParceler> List<Path>,
        val degrees: IntArray
    ) : ParcelableState
}
