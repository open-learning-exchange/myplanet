package org.ole.planet.myplanet.ui.teams.resources

import android.content.DialogInterface
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.base.BaseTeamFragment
import org.ole.planet.myplanet.callback.OnResourcesUpdateListener
import org.ole.planet.myplanet.callback.OnTeamPageListener
import org.ole.planet.myplanet.databinding.FragmentTeamResourceBinding
import org.ole.planet.myplanet.databinding.MyLibraryAlertdialogBinding
import org.ole.planet.myplanet.model.MyLibrary
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.model.TeamResourceDto
import org.ole.planet.myplanet.ui.components.CheckboxAdapter
import org.ole.planet.myplanet.ui.resources.AddResourceFragment
import org.ole.planet.myplanet.utils.collectLatestWhenStarted

@AndroidEntryPoint
class TeamResourcesFragment : BaseTeamFragment(), OnTeamPageListener, OnResourcesUpdateListener {
    private var _binding: FragmentTeamResourceBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapterLibrary: TeamResourcesAdapter
    private val viewModel: TeamResourcesViewModel by viewModels()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentTeamResourceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        showLibraryList()
        binding.fabAddResource.isVisible = false
        binding.fabAddResource.setOnClickListener { showResourceListDialog() }

        collectLatestWhenStarted(isMemberFlow) { isMember ->
            binding.fabAddResource.isVisible = isMember
        }
        collectLatestWhenStarted(viewModel.uiState) { state ->
            state?.let { renderResources(it) }
        }
    }

    override fun onResume() {
        super.onResume()
        showLibraryList()
    }

    override fun onNewsItemClick(news: News?) {}
    override fun clearImages() {
        imageList.clear()
        llImage?.removeAllViews()
    }

    private fun showLibraryList(force: Boolean = false) {
        if (!isAdded || activity == null) return
        if (force) {
            viewModel.reload(teamId, user?.id)
        } else {
            viewModel.loadResources(teamId, user?.id)
        }
    }

    private fun renderResources(state: TeamResourcesUiState) {
        val safeActivity = activity ?: return

        if (!::adapterLibrary.isInitialized) {
            adapterLibrary = TeamResourcesAdapter(
                safeActivity,
                state.canRemove,
                this@TeamResourcesFragment,
                dispatcherProvider,
                ) { resource, position ->
                handleResourceRemoval(resource, position)
            }
            binding.rvResource.layoutManager = GridLayoutManager(safeActivity, 3)
            binding.rvResource.adapter = adapterLibrary
        }

        adapterLibrary.canRemoveResources = state.canRemove
        adapterLibrary.submitList(state.resources) {
            checkAndShowNoData()
        }
    }

    private fun showResourceListDialog() {
        if (!isAdded || activity == null) return
        val safeActivity = activity ?: return

        viewLifecycleOwner.lifecycleScope.launch {
            val availableLibraries = viewModel.getAvailableResources(teamId)

            val titleView = TextView(safeActivity).apply {
                text = getString(R.string.select_resource)
                setTextColor(context.getColor(R.color.daynight_textColor))
                setPadding(75, 50, 0, 0)
                textSize = 24f
                typeface = Typeface.DEFAULT_BOLD
            }

            val myLibraryAlertdialogBinding = MyLibraryAlertdialogBinding.inflate(layoutInflater)
            val alertDialogBuilder = AlertDialog.Builder(safeActivity)
                .setCustomTitle(titleView)

            alertDialogBuilder.setView(myLibraryAlertdialogBinding.root)
                .setPositiveButton(R.string.add) { _: DialogInterface?, _: Int ->
                    val selectedResources = (myLibraryAlertdialogBinding.alertDialogListView.adapter as CheckboxAdapter).selectedItemsList
                        .map { index -> availableLibraries[index] }
                        .mapNotNull {
                            val id = it._id
                            if (id != null) TeamResourceDto(id, it.title) else null
                        }
                    viewLifecycleOwner.lifecycleScope.launch {
                        viewModel.addResources(teamId, selectedResources, user?.id)
                        showLibraryList(force = true)
                    }
                }
                .setNeutralButton(R.string.create_new_resource) { _: DialogInterface?, _: Int ->
                    showAddResourceFragment()
                }
                .setNegativeButton(R.string.cancel, null)

            val alertDialog = alertDialogBuilder.create()
            alertDialog.window?.setBackgroundDrawableResource(R.color.card_bg)
            listSetting(alertDialog, availableLibraries, myLibraryAlertdialogBinding.alertDialogListView)
        }
    }

    private fun showAddResourceFragment() {
        val fragment = AddResourceFragment()
        fragment.arguments = Bundle().apply {
            putInt("type", 0)
            putString("teamId", teamId)
        }
        childFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentDetached(fm: FragmentManager, f: Fragment) {
                if (f === fragment) {
                    fm.unregisterFragmentLifecycleCallbacks(this)
                    showLibraryList(force = true)
                }
            }
        }, false)
        fragment.show(childFragmentManager, "AddResourceFragment")
    }

    private fun listSetting(alertDialog: AlertDialog, libraries: List<MyLibrary>, lv: RecyclerView) {
        val names = libraries.map { it.title ?: "" }
        val adapter = CheckboxAdapter {
            alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = (lv.adapter as CheckboxAdapter).selectedItemsList.isNotEmpty()
        }
        adapter.submitList(names)
        lv.layoutManager = LinearLayoutManager(requireActivity())
        lv.adapter = adapter
        alertDialog.show()
        alertDialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = (lv.adapter as CheckboxAdapter).selectedItemsList.isNotEmpty()
    }

    fun checkAndShowNoData() {
        val binding = _binding ?: return
        if (::adapterLibrary.isInitialized) {
            showNoData(binding.tvNodata, adapterLibrary.itemCount, "teamResources")
        }
    }

    override fun onResourceListUpdated() {
        checkAndShowNoData()
    }

    override fun onResourceUpdateFailed(messageResId: Int) {
        view?.let {
            Snackbar.make(it, getString(messageResId), Snackbar.LENGTH_LONG).show()
        }
    }

    private fun handleResourceRemoval(resource: MyLibrary, position: Int) {
        val resourceId = resource.id ?: resource.resourceId
        if (resourceId.isNullOrBlank()) {
            onResourceUpdateFailed(R.string.failed_to_remove_resource)
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                viewModel.removeResource(teamId, resourceId)
            }.onSuccess {
                adapterLibrary.removeResourceAt(position)
            }.onFailure {
                onResourceUpdateFailed(R.string.failed_to_remove_resource)
            }
        }
    }

    override fun onAddCourse() {}

    override fun onAddDocument() {
        showResourceListDialog()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
