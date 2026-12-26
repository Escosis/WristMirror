package io.github.escosis.hwtfaceswap.ui

import io.github.escosis.hwtfaceswap.IntroductionContent

private fun String.searchKey() = filterNot(Char::isWhitespace).lowercase()

internal class HelpQuestion(val title: String, vararg paragraphs: String, aliases: String = "") {
    val answers = paragraphs.map(IntroductionContent::parseInlineBold)
    private val searchable = buildList {
        add(title.searchKey())
        answers.forEach { parts -> add(parts.joinToString("") { it.text }.searchKey()) }
        addAll(aliases.lowercase().split(' '))
    }

    fun matches(keyword: String) = searchable.any { keyword in it }
}

internal object TroubleshootingContent {
    private val sections = linkedMapOf(
        "连接与配对" to listOf(
            HelpQuestion(
                "搜不到手表或手环怎么办？",
                "允许腕镜打开手机蓝牙及访问「附近的设备」。旧版 Android 还需要定位权限。",
                "打开「设备」→「添加设备」，点右上角的「…」，开启**显示所有设备**，再下拉刷新。",
                aliases = "搜不到设备 找不到手表 搜索不到 扫描 蓝牙权限",
            ),
            HelpQuestion(
                "华为 ID 在哪里获取？",
                "连接设备前，在「设备」中选中手表，点「配置华为 ID」→「一键获取华为 ID」。",
                "用运动健康的同一账号登录。返回腕镜后，核对自动填入的 ID，再点「保存 ID」。",
                "获取到 ID 后会清除会话数据以保证账号安全性。",
            ),
            HelpQuestion(
                "手表提示清空数据怎么办？",
                "这说明填写的华为 ID 与手表中的不一致，请**不要确认**！。回到「设备」→「配置华为 ID」，确认与运动健康使用的是同一账号后再连接。",
                aliases = "清除数据 恢复出厂设置",
            ),
            HelpQuestion(
                "能搜到设备，为什么连不上？",
                "优先**清理运动健康后台**，避免两个应用同时连接手表。",
                "在腕镜点「连接手表」，留意手机和手表上的配对请求，确认是自己的设备后再接受。",
                "如果仍然无法连接，可在手表上打开「设置」→「蓝牙」→「连接新手机」，断开原来的连接后再试。",
                aliases = "连接失败 连接超时 配对失败 无法配对 连接不上",
            ),
            HelpQuestion(
                "WATCH 切换模式后连不上怎么办？",
                "在全能模式和省电模式之间切换后，如果连接失败，先在「设备」页断开或取消连接，再点「重新协议绑定」。",
                "重新绑定可能影响手表与其他应用的连接。请看清提示，不要误点「解除配对」。",
            ),
        ),
        "HWT 文件与安装" to listOf(
            HelpQuestion(
                "用卓易通时找不到 HWT 文件？",
                "卓易通的文件选择器打开的是鸿蒙「文件管理」中的**兼容应用数据**目录。",
                "先把 HWT 文件复制到这个目录中，再回到腕镜选择。",
            ),
            HelpQuestion(
                "直接安装和替换安装有什么区别？",
                "**直接安装**会新增一个表盘，不覆盖已有表盘。",
                "**替换安装会覆盖原表盘**。建议先从运动健康的「官方免费表盘」中下载一个普通表盘，或选一个不再使用的表盘。",
                "如果想恢复原表盘，只要运动健康仍提供该表盘，就可以重新下载。",
                "二者各有其范围限制，参见下一个问题。",
            ),
            HelpQuestion(
                "我的手表适合哪种 HWT 格式和安装方式？",
                "选择 HWT 后，展开「HWT 文件」查看格式和适用说明。",
                "**WATCH 全能模式**：选择 XML 或兼容格式，只能直接安装。",
                "**WATCH 省电模式、GT、FIT 等**：选择 BIN 或兼容格式，可替换普通表盘。固件版本早于 6.0.0.32 时，也可以尝试直装。",
                aliases = "安装失败 直装失败 不能直装 格式不支持",
            ),
            HelpQuestion(
                "点了「替换安装」，怎么没开始？",
                "这个按钮会带你到表盘列表。展开要覆盖的普通表盘，点**替换**，核对目标后再确认。",
                "如果「替换」是灰色的，先确认 HWT 是 BIN 或兼容格式，再点「刷新列表」。预置表盘、相册表盘和没有版本信息的表盘不能作为替换目标。",
                aliases = "无法替换 替换失败 不能替换",
            ),
        ),
        "安装结果与反馈" to listOf(
            HelpQuestion(
                "提示数量已达上限或空间不足怎么办？",
                "表盘数量已达上限时，先在手表上删除一个不用的表盘。存储空间不足时，也可以清理不需要的音乐。",
                "回到腕镜，点「刷新列表」后再试。",
            ),
            HelpQuestion(
                "进度卡在 100%「核对操作结果」后超时，原表盘被删除？",
                "如果超时，原表盘被删除是正常现象，这说明设备并没有接纳这次替换。",
                "这种现象偶发，目前不清楚原因，可以尝试下一个问题的解决方案。",
            ),
            HelpQuestion(
                "出现其他未提及问题？",
                "可以优先重试、更改被替换的表盘、更改用于替换的表盘、更换手机。",
                "如果实在无法解决，可在复现问题后，打开「设置」→「运行日志」→「导出日志」，保存后使用网盘发送给我诊断，或直接提交 Issue。",
                "反馈时建议说明使用的手机型号和版本、操作步骤和错误提示。",
            ),
        ),
    )

    fun search(query: String): Map<String, List<HelpQuestion>> {
        val keyword = query.searchKey()
        if (keyword.isEmpty()) return sections
        return sections.mapValues { (title, questions) ->
            if (keyword in title.searchKey()) questions else questions.filter { it.matches(keyword) }
        }.filterValues { it.isNotEmpty() }
    }
}
