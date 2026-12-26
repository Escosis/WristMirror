package io.github.escosis.hwtfaceswap.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.escosis.hwtfaceswap.R
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun TroubleshootingScreen(onBack: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(query) { TroubleshootingContent.search(query) }
    val searching = query.isNotBlank()
    val listState = rememberLazyListState()
    CollapsingPage(
        title = "疑难解答",
        fullscreen = true,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_keyboard_backspace),
                    contentDescription = "返回",
                    tint = MiuixTheme.colorScheme.onSurface,
                )
            }
        },
        scrollingBottomContent = { collapsedFraction ->
            PageSearchBar(
                placeholder = "搜索问题或关键词",
                query = query,
                onQueryChange = {
                    query = it
                    listState.requestScrollToItem(0)
                },
                collapsedFraction = collapsedFraction,
            )
        },
    ) { insets, scrollModifier ->
        LazyColumn(
            state = listState,
            modifier = scrollModifier.fillMaxSize().consumeWindowInsets(insets).imePadding(),
            contentPadding = pageContentPadding(insets),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            results.forEach { (title, questions) ->
                item(key = title) {
                    Column {
                        SectionHeading(title)
                        Card(Modifier.fillMaxWidth()) {
                            questions.forEachIndexed { index, question ->
                                if (index > 0) HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    thickness = 0.5.dp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.2f),
                                )
                                key(question.title, searching) {
                                    QuestionRow(question, initiallyExpanded = searching)
                                }
                            }
                        }
                    }
                }
            }
            if (results.isEmpty()) {
                item(key = "no_match") {
                    EmptyCard("没有找到相关问题", "试试「配对」「华为 ID」或「替换」，也可以清除搜索查看全部问题。", WatchIcons.Search)
                }
            }
        }
    }
}

@Composable
private fun QuestionRow(question: HelpQuestion, initiallyExpanded: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "展开解答")
    val focus = LocalFocusManager.current
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(requester).animateContentSize(tween(180)) { before, after ->
            if (expanded && after.height > before.height) scope.launch { requester.bringIntoView() }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(role = Role.Button, onClickLabel = if (expanded) "收起解答" else "展开解答") {
                    focus.clearFocus()
                    expanded = !expanded
                }
                .heightIn(min = 52.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                question.title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body1,
                fontWeight = FontWeight.Medium, color = if (expanded) colors.primary else colors.onSurface,
            )
            Icon(
                WatchIcons.Expand, contentDescription = null, modifier = Modifier.size(20.dp).rotate(rotation),
                tint = if (expanded) colors.primary else colors.onSurfaceVariantActions,
            )
        }
        if (expanded) AnswerText(question, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp))
    }
}

@Composable
private fun AnswerText(question: HelpQuestion, modifier: Modifier) {
    val paragraphs = remember(question) {
        question.answers.map { parts ->
            buildAnnotatedString {
                parts.forEach { part ->
                    if (part.bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part.text) }
                    else append(part.text)
                }
            }
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        paragraphs.forEach { Text(it, fontSize = 15.sp, lineHeight = 23.sp) }
    }
}
