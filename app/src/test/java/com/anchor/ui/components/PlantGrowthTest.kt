package com.anchor.ui.components

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlantGrowthTest {

    @Test
    fun `no streak is a seed`() {
        val seed = PlantGrowth(0)
        assertThat(seed.height).isEqualTo(0f)
        assertThat(seed.leaves).isEqualTo(0)
        assertThat(seed.stage).isEqualTo("a seed")
        assertThat(PlantGrowth(-1).stage).isEqualTo("a seed")
    }

    @Test
    fun `it sprouts, leafs out, buds and flowers`() {
        assertThat(PlantGrowth(1).stage).isEqualTo("a sprout")
        assertThat(PlantGrowth(5).stage).isEqualTo("a young plant with 5 leaves")
        assertThat(PlantGrowth(14).stage).isEqualTo("in bud")
        assertThat(PlantGrowth(29).budding).isTrue()
        assertThat(PlantGrowth(30).stage).isEqualTo("in flower")
        assertThat(PlantGrowth(30).budding).isFalse()
    }

    @Test
    fun `it grows fast at first, then levels off at full height`() {
        val heights = listOf(1, 7, 14, 30).map { PlantGrowth(it).height }
        assertThat(heights).isInStrictOrder()
        assertThat(PlantGrowth(7).height - PlantGrowth(1).height)
            .isGreaterThan(PlantGrowth(30).height - PlantGrowth(24).height)
        assertThat(PlantGrowth(90).height).isEqualTo(1f)
        assertThat(PlantGrowth(90).leaves).isEqualTo(PlantGrowth.MAX_LEAVES)
    }
}
