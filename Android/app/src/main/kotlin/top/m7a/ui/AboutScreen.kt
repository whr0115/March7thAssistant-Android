package top.m7a.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.m7a.R

/** 把 README 顶部那句身份声明和二改功能全集搬进 App，附反馈入口。纯 UI，零风险。 */
@Composable
internal fun AboutScreen(actions: AppActions, navigator: Navigator) {
    Column(Modifier.fillMaxSize()) {
        SubPageBar(tr(R.string.about_title), navigator.back)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                tr(R.string.about_headline),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Notice(tr(R.string.about_disclaimer), tone = Tone.WARNING)
            SectionLabel(tr(R.string.about_intro_title))
            PanelCard { BodyText(tr(R.string.about_intro)) }
            SectionLabel(tr(R.string.about_features_title))
            PanelCard { BodyText(tr(R.string.about_features_body)) }
            SectionLabel(tr(R.string.about_feedback_title))
            PanelCard { BodyText(tr(R.string.about_feedback_body)) }
            BigActionButton(tr(R.string.about_open_feedback), { navigator.open(SubPage.FEEDBACK) })
            BigActionButton(tr(R.string.about_open_project), actions.openProjectPage, style = ActionStyle.PLAIN)
        }
    }
}
