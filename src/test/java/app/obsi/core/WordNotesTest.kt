package app.obsi.core

import app.obsi.core.ai.WordNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordNotesTest {
    private val reply = """Sure: {"pos":"adjective, noun","say":"ˈkɑːdɪnəl","meanings":[{"pos":"adjective","def":"Of the greatest importance.","example":"A cardinal rule."},{"pos":"noun","def":"A senior priest.","example":""},{"pos":"noun","def":""}],"use":["Before a noun: a cardinal sin."],"mistakes":[],"like":[{"word":"chief","diff":"plainer"},{"word":""}],"roots":"From Latin cardo, hinge.","examples":["Rule one is cardinal."]}"""

    @Test fun aReplyIsMadeSafe() {
        val n = WordNotes.parse(reply)!!
        assertEquals(2, n.meanings.size)
        assertEquals(listOf("chief"), n.like.map { it.word })
        assertNull(WordNotes.parse("no json"))
        assertNull(WordNotes.parse("""{"meanings":[]}"""))
    }

    // The same text the plugin writes for the same answer (Spaced Writing wordNoteText).
    @Test fun theNoteIsThePluginsShape() {
        val t = WordNotes.text("cardinal", "most important", WordNotes.parse(reply)!!, "2026-12-09", "deepseek-chat")
        val want = """---
tags:
  - vocab
word: cardinal
pos: adjective, noun
say: "ˈkɑːdɪnəl"
dateCreated: 2026-12-09
madeBy: deepseek-chat
---

> [!abstract] The meaning you are learning
> most important

## Meanings

1. *adjective*: Of the greatest importance.
    - "A cardinal rule."
2. *noun*: A senior priest.

## How to use it

- Before a noun: a cardinal sin.

## Close words

- **chief**: plainer

## Roots

From Latin cardo, hinge.

## Examples

- Rule one is cardinal.
"""
        assertEquals(want, t)
    }

    @Test fun fileNamesAndFolder() {
        assertEquals("a cardinal sin", WordNotes.fileName("  a cardinal  sin? "))
        assertEquals("Words", WordNotes.folderFrom(null))
        assertEquals("Vocab/Notes", WordNotes.folderFrom("""{"settings":{"wordFolder":"/Vocab/Notes/"}}"""))
        assertEquals("Words", WordNotes.folderFrom("""{"wordFolder":"../x"}"""))
        assertTrue(WordNotes.fileName("").isNotEmpty())
    }
}
