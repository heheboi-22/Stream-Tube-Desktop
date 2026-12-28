package com.streamtube.app.ui

import androidx.annotation.StringRes
import com.streamtube.app.R
import com.streamtube.app.data.prefs.SbCategory
import com.streamtube.app.data.prefs.SegmentAction

/** The UI names of SponsorBlock categories, kept out of the data layer so it stays resource-free. */
@StringRes
fun SbCategory.labelRes(): Int = when (this) {
    SbCategory.Sponsor -> R.string.sb_category_sponsor
    SbCategory.SelfPromo -> R.string.sb_category_selfpromo
    SbCategory.Interaction -> R.string.sb_category_interaction
    SbCategory.Intro -> R.string.sb_category_intro
    SbCategory.Outro -> R.string.sb_category_outro
    SbCategory.Preview -> R.string.sb_category_preview
    SbCategory.Filler -> R.string.sb_category_filler
    SbCategory.MusicOfftopic -> R.string.sb_category_music_offtopic
    SbCategory.Highlight -> R.string.sb_category_highlight
}

/** The UI descriptions of SponsorBlock categories. */
@StringRes
fun SbCategory.descriptionRes(): Int = when (this) {
    SbCategory.Sponsor -> R.string.sb_category_sponsor_description
    SbCategory.SelfPromo -> R.string.sb_category_selfpromo_description
    SbCategory.Interaction -> R.string.sb_category_interaction_description
    SbCategory.Intro -> R.string.sb_category_intro_description
    SbCategory.Outro -> R.string.sb_category_outro_description
    SbCategory.Preview -> R.string.sb_category_preview_description
    SbCategory.Filler -> R.string.sb_category_filler_description
    SbCategory.MusicOfftopic -> R.string.sb_category_music_offtopic_description
    SbCategory.Highlight -> R.string.sb_category_highlight_description
}

/** The UI names of what SponsorBlock may do with a category. */
@StringRes
fun SegmentAction.labelRes(): Int = when (this) {
    SegmentAction.Skip -> R.string.sb_action_skip
    SegmentAction.Ask -> R.string.sb_action_ask
    SegmentAction.Show -> R.string.sb_action_show
    SegmentAction.Off -> R.string.sb_action_off
}
