package app.obsi.core

import app.obsi.core.obsidian.ObsidianHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianHtmlTest {
    private val note = """---
title: "Biology 20 Unit D – Chapter 8: Circulation and Immunity"
course: Biology 20
tags:
  - biology
  - School
---

# The Structure of Blood Vessels

- Capillary walls are a **single cell thick**.

![[bio20-ch8-slide-artery-vein-capillary.png]]

*From the slides: an artery connects through capillaries to a vein.*

![[bio20-ch8-slide-blood-flow-in-veins.png|380]] ![[missing-picture.jpg|300]]

| | Arteries | Veins | Capillaries |
|---|---|---|---|
| Wall | Thick | Thin | One cell |

```mermaid
flowchart LR
VC[Vena cava<br/>O₂-poor from body] --> RA[Right atrium]
RA --> RV[Right ventricle]
RV --> L((Lungs<br/>pick up O₂))
```

> [!tip] Remember
> Veins have **valves**. See [[Heart|the heart]].
%% a comment %%
"""

    private val html = ObsidianHtml.render(note) { name -> if (name.startsWith("bio20")) "file:///p/$name" else null }

    @Test fun thePropertiesAreLeftOut() {
        assertFalse(html, html.contains("course:"))
        assertFalse(html, html.contains("---"))
    }

    @Test fun picturesFromTheVaultShow() {
        assertTrue(html, html.contains("<img alt=\"bio20-ch8-slide-artery-vein-capillary\" src=\"file:///p/bio20-ch8-slide-artery-vein-capillary.png\">"))
        assertTrue(html, html.contains("src=\"file:///p/bio20-ch8-slide-blood-flow-in-veins.png\""))
        // Not in the vault: its name, not the raw link.
        assertTrue(html, html.contains("<i>missing-picture.jpg</i>"))
        assertFalse(html, html.contains("![["))
    }

    @Test fun tablesAreDrawn() {
        assertTrue(html, html.contains("<table><tr><th></th><th>Arteries</th><th>Veins</th><th>Capillaries</th></tr><tr><td>Wall</td><td>Thick</td>"))
        assertFalse(html, html.contains("|---"))
    }

    @Test fun aFlowchartShowsItsSteps() {
        assertTrue(html, html.contains("<p><b>Vena cava O₂-poor from body → Right atrium → Right ventricle → Lungs pick up O₂</b></p>"))
        assertFalse(html, html.contains("flowchart"))
    }

    @Test fun calloutsLinksAndMarks() {
        assertTrue(html, html.contains("<blockquote><p><b>Remember</b><br>Veins have <b>valves</b>. See the heart.</p></blockquote>"))
        assertTrue(html, html.contains("<li>Capillary walls are a <b>single cell thick</b>.</li>"))
        assertTrue(html, html.contains("<i>From the slides: an artery connects through capillaries to a vein.</i>"))
        assertFalse(html, html.contains("comment"))
    }

    @Test fun picturesAreListed() {
        assertEquals(
            listOf("bio20-ch8-slide-artery-vein-capillary.png", "bio20-ch8-slide-blood-flow-in-veins.png", "missing-picture.jpg"),
            ObsidianHtml.embeds(note),
        )
    }

    @Test fun nestedListsAndCodeKeepTheirMarks() {
        val h = ObsidianHtml.render("- one\n  - two\n- three\n\nUse `a*b*c` here")
        assertEquals("<ul><li>one<ul><li>two</li></ul></li><li>three</li></ul><p>Use <code>a*b*c</code> here</p>", h)
        assertEquals("<ol><li>a<ul><li>b<ul><li>c</li></ul></li></ul></li></ol>", ObsidianHtml.render("1. a\n  - b\n    - c"))
    }

    @Test fun anExcalidrawDrawingIsAPictureNotItsName() {
        val src = "Plan:\n\n![[Garden plan.excalidraw]]\n\n![[Shed.excalidraw.md|300]]\n\n![[Other note]]"
        assertEquals(listOf("Garden plan.excalidraw", "Shed.excalidraw.md"), ObsidianHtml.drawings(src))
        assertTrue(ObsidianHtml.embeds(src).isEmpty())
        val html = ObsidianHtml.render(src) { if (it.lowercase() == "garden plan.excalidraw") "file:///p/garden.svg" else null }
        assertTrue(html, html.contains("<img alt=\"Garden plan\" src=\"file:///p/garden.svg\">"))
        // Not found in the vault: its name shows, without the file type.
        assertTrue(html, html.contains("<i>Shed</i>"))
    }
}
