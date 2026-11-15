package com.mwbm.clearlist.testing.iossources

import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The module's own `strings.xml`, as a source-pin test compares it with iOS's words. */
public object AndroidStrings {
    /** `\'` is an apostrophe, the one escape most strings use. */
    public fun apostrophes(raw: String): String = raw.replace("\\'", "'")

    /**
     * Every `<string>` of [path] (relative to the module's folder, where tests run) by name, each text through [unescape].
     */
    public fun read(
        path: String = "src/main/res/values/strings.xml",
        unescape: (String) -> String = ::apostrophes,
    ): Map<String, String> {
        val nodes =
            DocumentBuilderFactory
                .newInstance()
                .newDocumentBuilder()
                .parse(File(path))
                .getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val node = nodes.item(index) as Element
            node.getAttribute("name") to unescape(node.textContent)
        }
    }
}
