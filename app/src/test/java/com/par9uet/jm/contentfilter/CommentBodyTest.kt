package com.par9uet.jm.contentfilter

import com.par9uet.jm.data.models.Comment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentBodyTest {
    @Test
    fun keepsConsecutiveEmojiInTheirOriginalOrderAndPreservesTextMarkup() {
        val body = parseCommentBody(
            """<div><b>真好</b><img src="https://www.cdnutc.cc/media/emoji/0003.png" alt="妙啊"><img src="/media/emoji/0003.png" alt="妙啊"><br>赞</div>""",
        )

        assertTrue(body.hasContent)
        assertEquals(List(2) { CommentEmoji("/media/emoji/0003.png", "[妙啊]") }, body.emojis.values.toList())
        val (first, second) = body.emojis.keys.toList()
        assertEquals("<div><b>真好</b>$first$second<br>赞</div>", body.html)
    }

    @Test
    fun recognizesAValidEmojiAndIgnoresOtherImagesAndBlankMarkup() {
        assertFalse(parseCommentBody("<div>&nbsp;<br>　</div>").hasContent)
        assertFalse(parseCommentBody("""<img src="https://anything.example/picture.png">""").hasContent)
        assertFalse(parseCommentBody("""<img src="http://anything.example/media/emoji/0003.png">""").hasContent)

        val emoji = parseCommentBody("""<img src="/media/emoji/0004.png">""")
        assertTrue(emoji.hasContent)
        assertEquals(CommentEmoji("/media/emoji/0004.png", "[表情]"), emoji.emojis.values.single())
    }

    @Test
    fun dropsEmptyLeavesButKeepsEmojiAndThreadsWithVisibleReplies() {
        val emoji = comment(2, """<img src="/media/emoji/0004.png" alt="脫單doge">""")
        val thread = comment(3, "<div></div>", listOf(comment(4, "还有回复")))
        val parent = comment(1, "正文", listOf(comment(5, "<div>&nbsp;</div>"), emoji, thread))

        assertEquals(listOf(emoji, thread), parent.withoutEmptyReplies().replyCommentList)
    }

    private fun comment(id: Int, content: String, replies: List<Comment> = emptyList()) = Comment(
        1, 1215070, id, "", content, "reader", "", "", 0, false, replies,
    )
}
