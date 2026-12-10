package com.bellows.kestrel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tests for the GitHub link parser used by [Memory.Live] (live info fetch). */
class GithubLinkTest {

    private fun parse(t: String) = Memory.Live.githubLinkParse(t)

    @Test fun bareRepoUrl() {
        val l = parse("github.com/bellows-studio/kestrel")!!
        assertEquals("bellows-studio", l.owner)
        assertEquals("kestrel", l.repo)
        assertNull(l.branch)
        assertNull(l.path)
    }

    @Test fun repoUrlInsideASentence() {
        val l = parse("what does github.com/bellows-studio/kestrel do?")!!
        assertEquals("kestrel", l.repo)
        assertNull(l.branch)
    }

    @Test fun httpsAndDottedOwner() {
        val l = parse("https://github.com/my.org/my_repo")!!
        assertEquals("my.org", l.owner)
        assertEquals("my_repo", l.repo)
    }

    @Test fun wwwSubdomain() {
        val l = parse("www.github.com/o/r")!!
        assertEquals("o", l.owner)
    }

    @Test fun blobUrlExtractsBranchAndPath() {
        val l = parse("https://github.com/o/r/blob/main/src/App.kt")!!
        assertEquals("main", l.branch)
        assertEquals("src/App.kt", l.path)
    }

    @Test fun rawAndTreeUrlsExtractBranchAndPath() {
        val raw = parse("github.com/o/r/raw/develop/README.md")!!
        assertEquals("develop", raw.branch)
        assertEquals("README.md", raw.path)
        val tree = parse("github.com/o/r/tree/v1.1.0/lib/x.c")!!
        assertEquals("v1.1.0", tree.branch)
        assertEquals("lib/x.c", tree.path)
    }

    @Test fun gitSuffixStripped() {
        assertEquals("r", parse("github.com/o/r.git")!!.repo)
    }

    @Test fun trailingPunctuationStripped() {
        assertEquals("r", parse("see github.com/o/r.")!!.repo)
        assertEquals("a.kt", parse("(github.com/o/r/blob/main/a.kt)")!!.path)
    }

    @Test fun gistSubdomainDoesNotMatch() {
        assertNull(parse("https://gist.github.com/o/abc123"))
    }

    @Test fun gitlabDoesNotMatch() {
        assertNull(parse("look at gitlab.com/o/r"))
    }

    @Test fun plainWordGithubDoesNotMatch() {
        assertNull(parse("my github profile is great"))
    }
}
