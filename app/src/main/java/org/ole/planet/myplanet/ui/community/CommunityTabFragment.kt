package org.ole.planet.myplanet.ui.community

import android.os.Bundle
import android.view.View
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.ole.planet.myplanet.base.BaseBindingFragment
import org.ole.planet.myplanet.databinding.FragmentTeamDetailBinding
import org.ole.planet.myplanet.utils.StringUtils

@AndroidEntryPoint
class CommunityTabFragment : BaseBindingFragment<FragmentTeamDetailBinding>(FragmentTeamDetailBinding::inflate) {
    private val viewModel: CommunityTabViewModel by viewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            val state = viewModel.state.filterNotNull().first()
            binding.viewPager2.adapter = CommunityPagerAdapter(this@CommunityTabFragment, state.planetViewInId, false, state.planetType)
            TabLayoutMediator(binding.tabLayout, binding.viewPager2) { tab, position ->
                tab.text = (binding.viewPager2.adapter as CommunityPagerAdapter).getPageTitle(position)
            }.attach()
            binding.title.text = StringUtils.capitalizeFirst(state.title)
            binding.subtitle.text = StringUtils.capitalizeFirst(state.planetType)
            binding.llActionButtons.visibility = View.GONE
        }
    }
}
