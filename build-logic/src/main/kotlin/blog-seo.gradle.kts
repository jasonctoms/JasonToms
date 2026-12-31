import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val blogPostsDir = layout.projectDirectory.dir("src/commonMain/composeResources/files/blog")

val generateBlogIndex = tasks.register<GenerateBlogIndex>("generateBlogIndex") {
    postsDir.set(blogPostsDir)
    outputDir.set(layout.buildDirectory.dir("generated/blogIndex/kotlin"))
}

val generateSeoFiles = tasks.register<GenerateSeoFiles>("generateSeoFiles") {
    postsDir.set(blogPostsDir)
    templateFile.set(layout.projectDirectory.file("src/wasmJsMain/seoTemplate/index.html"))
    postTemplateFile.set(layout.projectDirectory.file("src/wasmJsMain/seoTemplate/post.html"))
    outputDir.set(layout.buildDirectory.dir("generated/seo"))
}

/**
 * A blog post found on disk, parsed from its file name and front matter. Shared by
 * [GenerateBlogIndex] and [GenerateSeoFiles] so both stay in sync with the posts on disk without
 * hand-editing anything when a post is added.
 *
 * Each post is named after its date (`2026-09-21.md`), which is also its URL, and starts with
 * front matter holding its title:
 * ```
 * ---
 * title: My first post
 * ---
 * ```
 */
data class BlogPostFile(val date: LocalDate, val title: String, val body: String) {
    /** The post's identifier in URLs, e.g. `2026-09-21`, matching [BlogPost.id][blog.BlogPost.id]. */
    val id: String get() = date.toString()

    companion object {
        /**
         * The front matter block, capturing its inner lines. Mirrors the regex [BlogPost.loadMarkdown]
         * uses at runtime to strip it, so the [body] read here is exactly what the app renders.
         */
        private val frontMatter = Regex("""^---\r?\n([\s\S]*?)\r?\n---[ \t]*(?:\r?\n|$)""")

        /** Scans [postsDir] for blog posts, since Compose resources can't list a directory at runtime. */
        fun readAll(postsDir: File): List<BlogPostFile> {
            val files = postsDir.listFiles { file -> file.extension == "md" }.orEmpty()
            return files
                .map { file ->
                    val date = runCatching { LocalDate.parse(file.nameWithoutExtension) }.getOrElse {
                        throw GradleException("Blog post ${file.name} must be named after its date, like 2026-09-21.md")
                    }
                    val text = file.readText()
                    val match = frontMatter.find(text)
                        ?: throw GradleException("Blog post ${file.name} must start with front matter (a title between two --- lines)")
                    val title = match.groupValues[1].lineSequence()
                        .map { it.split(":", limit = 2) }
                        .firstOrNull { it.size == 2 && it[0].trim() == "title" }
                        ?.get(1)?.trim()?.removeSurrounding("\"")
                        ?.takeUnless { it.isBlank() }
                        ?: throw GradleException("Blog post ${file.name} is missing a title in its front matter")
                    BlogPostFile(date = date, title = title, body = text.substring(match.range.last + 1))
                }
                .sortedByDescending { it.date }
        }
    }
}

/**
 * A small, purpose-built markdown-to-HTML converter for the static post pages [GenerateSeoFiles]
 * generates. It only needs to cover what the posts in this repo actually use (see the Markdown
 * renderer's own preview content in `BlogScreen.kt` for the same list): headings, bold, italic,
 * inline code, links, images, blockquotes, fenced code blocks and bullet lists. It is not a full CommonMark
 * implementation — the interactive app still renders the real thing via `markdown-renderer`; this
 * output only has to be honest, readable text for a crawler, not pixel-identical to it.
 */
object SimpleMarkdown {
    private val heading = Regex("""^(#{1,6})\s+(.*)$""")
    private val bullet = Regex("""^\s*[-*]\s+(.*)$""")
    private val blockquote = Regex("""^>\s?(.*)$""")
    private val fence = Regex("""^```.*$""")
    private val image = Regex("""!\[([^]]*)]\(\s*<?(https?://[^)\s>]+)>?(?:\s+(?:"[^"]*"|'[^']*'))?\s*\)""")
    private val link = Regex("""\[([^]]+)]\(([^)\s]+)\)""")
    private val bold = Regex("""\*\*([^*]+)\*\*|__([^_]+)__""")
    private val italic = Regex("""\*([^*]+)\*|_([^_]+)_""")
    private val inlineCode = Regex("""`([^`]+)`""")

    fun toHtml(markdown: String): String {
        val html = StringBuilder()
        var paragraph = mutableListOf<String>()
        var list = mutableListOf<String>()
        var quote = mutableListOf<String>()
        var inFence = false
        val fenceBody = StringBuilder()

        fun flushParagraph() {
            if (paragraph.isNotEmpty()) {
                html.append("<p>").append(inline(paragraph.joinToString(" "))).append("</p>\n")
                paragraph = mutableListOf()
            }
        }

        fun flushList() {
            if (list.isNotEmpty()) {
                html.append("<ul>\n")
                list.forEach { html.append("<li>").append(inline(it)).append("</li>\n") }
                html.append("</ul>\n")
                list = mutableListOf()
            }
        }

        fun flushQuote() {
            if (quote.isNotEmpty()) {
                html.append("<blockquote><p>").append(inline(quote.joinToString(" "))).append("</p></blockquote>\n")
                quote = mutableListOf()
            }
        }

        for (rawLine in markdown.lines()) {
            val line = rawLine.trimEnd('\r')
            if (inFence) {
                if (fence.matches(line)) {
                    html.append("<pre><code>").append(escapeHtml(fenceBody.toString())).append("</code></pre>\n")
                    fenceBody.clear()
                    inFence = false
                } else {
                    fenceBody.append(line).append('\n')
                }
                continue
            }
            when {
                fence.matches(line) -> {
                    flushParagraph(); flushList(); flushQuote(); inFence = true
                }
                line.isBlank() -> {
                    flushParagraph(); flushList(); flushQuote()
                }
                heading.matches(line) -> {
                    flushParagraph(); flushList(); flushQuote()
                    val (hashes, text) = heading.find(line)!!.destructured
                    html.append("<h${hashes.length}>").append(inline(text)).append("</h${hashes.length}>\n")
                }
                blockquote.matches(line) -> {
                    flushParagraph(); flushList()
                    quote.add(blockquote.find(line)!!.groupValues[1].trim())
                }
                bullet.matches(line) -> {
                    flushParagraph(); flushQuote()
                    list.add(bullet.find(line)!!.groupValues[1])
                }
                else -> {
                    flushList(); flushQuote()
                    paragraph.add(line.trim())
                }
            }
        }
        flushParagraph()
        flushList()
        flushQuote()
        return html.toString()
    }

    /** An image in a post, with the alt text it was given (which may be blank). */
    data class PostImage(val url: String, val alt: String)

    /** The first image in the post, ignoring any inside fenced code blocks, or null if it has none. */
    fun firstImage(markdown: String): PostImage? {
        var inFence = false
        for (rawLine in markdown.lines()) {
            if (fence.matches(rawLine)) {
                inFence = !inFence
            } else if (!inFence) {
                image.find(rawLine)?.let { return PostImage(url = it.groupValues[2], alt = it.groupValues[1]) }
            }
        }
        return null
    }

    /** A plain-text excerpt for meta descriptions: the post's first paragraph, stripped of markup. */
    fun excerpt(markdown: String, maxLength: Int): String {
        val firstParagraph = mutableListOf<String>()
        for (rawLine in markdown.lines()) {
            val withoutImages = image.replace(rawLine, "")
            // a line holding only an image has no text to excerpt
            if (withoutImages.isBlank() && rawLine.isNotBlank()) continue
            val line = withoutImages.trim()
            if (firstParagraph.isEmpty()) {
                if (line.isBlank() || heading.matches(line) || fence.matches(line)) continue
                firstParagraph.add(line)
            } else {
                if (line.isBlank()) break
                firstParagraph.add(line)
            }
        }
        val text = firstParagraph.joinToString(" ")
            .let { link.replace(it) { m -> m.groupValues[1] } }
            .let { bold.replace(it) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } } }
            .let { italic.replace(it) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } } }
            .let { inlineCode.replace(it) { m -> m.groupValues[1] } }
        if (text.length <= maxLength) return text
        return text.take(maxLength).substringBeforeLast(' ') + "…"
    }

    private fun inline(text: String): String {
        // finished HTML is swapped for placeholders, so the underscores and asterisks in URLs and
        // code aren't mistaken for the emphasis markers handled below
        val finished = mutableListOf<String>()
        fun protect(html: String): String {
            finished += html
            return "\u0000${finished.lastIndex}\u0000"
        }

        var result = escapeHtml(text)
        result = inlineCode.replace(result) { protect("<code>${it.groupValues[1]}</code>") }
        // images before links, since an image is a link with a ! in front
        result = image.replace(result) {
            val (alt, url) = it.destructured
            protect("<img src=\"${escapeQuotes(url)}\" alt=\"${escapeQuotes(alt)}\" loading=\"lazy\" style=\"max-width: 100%\">")
        }
        result = link.replace(result) { protect("<a href=\"${it.groupValues[2]}\">") + it.groupValues[1] + "</a>" }
        result = bold.replace(result) { "<strong>${it.groupValues[1].ifEmpty { it.groupValues[2] }}</strong>" }
        result = italic.replace(result) { "<em>${it.groupValues[1].ifEmpty { it.groupValues[2] }}</em>" }
        // newest first, as later HTML can contain earlier placeholders
        for (index in finished.indices.reversed()) {
            result = result.replace("\u0000$index\u0000", finished[index])
        }
        return result
    }

    private fun escapeQuotes(text: String) = text.replace("\"", "&quot;")

    private fun escapeHtml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/** Builds the list of blog posts the app displays, from the markdown files in [postsDir]. */
abstract class GenerateBlogIndex : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val postsDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val posts = BlogPostFile.readAll(postsDir.get().asFile)

        val entries = posts.joinToString(separator = "") { (date, title) ->
            "    BlogPost(date = LocalDate(${date.year}, ${date.monthValue}, ${date.dayOfMonth}), title = \"${title.escaped()}\"),\n"
        }
        val output = outputDir.get().asFile.resolve("blog/GeneratedBlogPosts.kt")
        output.parentFile.mkdirs()
        output.writeText(
            """
            |// Generated by the generateBlogIndex Gradle task from composeResources/files/blog. Do not edit.
            |package blog
            |
            |import kotlinx.datetime.LocalDate
            |
            |/** Newest first. */
            |internal val generatedBlogPosts: List<BlogPost> = listOf(
            |$entries)
            |""".trimMargin()
        )
    }

    private fun String.escaped() = replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
}

/**
 * Generates the static, crawlable files search engines need to find and index the blog: `index.html`
 * (from [templateFile], with the post list filled in and a fresh cache-busting build version stamped
 * onto the composeApp.js reference) plus `sitemap.xml` and the RSS feed `feed.xml`, built from the same markdown files
 * [generateBlogIndex] reads. This keeps both in sync with the posts on disk without hand-editing
 * either one when a post is added.
 */
abstract class GenerateSeoFiles : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val postsDir: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val templateFile: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val postTemplateFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val baseUrl = "https://jasontoms.com"
        val posts = BlogPostFile.readAll(postsDir.get().asFile)
        val out = outputDir.get().asFile
        out.mkdirs()
        val buildVersion = System.currentTimeMillis().toString()

        val postListItems = posts.joinToString(separator = "\n                ") { (date, title) ->
            "<li><a href=\"/blog/${date}\">${title.escapedHtml()}</a> — ${date.format(postDateFormat)}</li>"
        }
        var template = templateFile.get().asFile.readText()
        if (!template.contains(blogPostsMarker)) {
            throw GradleException("${templateFile.get().asFile.name} is missing the $blogPostsMarker marker")
        }
        if (!template.contains(buildVersionMarker)) {
            throw GradleException("${templateFile.get().asFile.name} is missing the $buildVersionMarker marker")
        }
        template = template.replace(blogPostsMarker, postListItems)
        template = template.replace(buildVersionMarker, buildVersion)
        out.resolve("index.html").writeText(template)

        generatePostPages(posts, baseUrl, buildVersion, out)

        val staticPages = listOf("" to "1.0", "portfolio" to "0.8", "blog" to "0.8")
        val urls = staticPages.joinToString(separator = "\n") { (path, priority) ->
            """
            |    <url>
            |        <loc>$baseUrl/$path</loc>
            |        <changefreq>monthly</changefreq>
            |        <priority>$priority</priority>
            |    </url>
            """.trimMargin()
        } + posts.joinToString(separator = "") { (date, _) ->
            """
            |
            |    <url>
            |        <loc>$baseUrl/blog/$date</loc>
            |        <lastmod>$date</lastmod>
            |        <changefreq>monthly</changefreq>
            |        <priority>0.6</priority>
            |    </url>""".trimMargin()
        }
        out.resolve("sitemap.xml").writeText(
            """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
            |$urls
            |</urlset>
            |""".trimMargin()
        )

        generateFeed(posts, baseUrl, out)
    }

    /**
     * Writes an RSS 2.0 feed of every post, in full, to `feed.xml`. Posts only have dates, so each
     * one is stamped as published at midnight UTC, and the feed's own build date is the newest
     * post's, which keeps the file unchanged between builds that add no posts.
     */
    private fun generateFeed(posts: List<BlogPostFile>, baseUrl: String, out: File) {
        val feedUrl = "$baseUrl/feed.xml"
        val items = posts.joinToString(separator = "") { (date, title, body) ->
            val url = "$baseUrl/blog/$date"
            """
            |
            |        <item>
            |            <title>${title.escapedXml()}</title>
            |            <link>$url</link>
            |            <guid isPermaLink="true">$url</guid>
            |            <pubDate>${date.toRfc822()}</pubDate>
            |            <description><![CDATA[${SimpleMarkdown.toHtml(body).escapedCdata()}]]></description>
            |        </item>""".trimMargin()
        }
        val lastBuildDate = posts.firstOrNull()?.let { "\n        <lastBuildDate>${it.date.toRfc822()}</lastBuildDate>" }.orEmpty()
        out.resolve("feed.xml").writeText(
            """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<rss version="2.0" xmlns:atom="http://www.w3.org/2005/Atom">
            |    <channel>
            |        <title>Jason Toms — Blog</title>
            |        <link>$baseUrl/blog</link>
            |        <description>Human thoughts from a human mind</description>
            |        <language>en-us</language>$lastBuildDate
            |        <atom:link href="$feedUrl" rel="self" type="application/rss+xml"/>$items
            |    </channel>
            |</rss>
            |""".trimMargin()
        )
    }

    private fun LocalDate.toRfc822(): String =
        atStartOfDay(java.time.ZoneOffset.UTC).format(DateTimeFormatter.RFC_1123_DATE_TIME)

    private fun String.escapedXml() = escapedHtml().replace("\"", "&quot;")

    /** A CDATA section ends at the first `]]>`, so one inside the content is split across two sections. */
    private fun String.escapedCdata() = replace("]]>", "]]]]><![CDATA[>")

    /**
     * Writes one static, crawlable page per post to `blog/<date>.html`. Cloudflare's asset routing
     * (`html_handling: auto-trailing-slash` in wrangler.jsonc) serves this file at the clean URL
     * `/blog/<date>` — the same path the app itself renders that post at, and the one real file
     * Cloudflare finds there before it would otherwise fall back to the SPA shell.
     */
    private fun generatePostPages(posts: List<BlogPostFile>, baseUrl: String, buildVersion: String, out: File) {
        val postTemplate = postTemplateFile.get().asFile
        val rawTemplate = postTemplate.readText()
        listOf(
            postTitleMarker, postTitleJsonMarker, postDescriptionMarker, postUrlMarker,
            postDateIsoMarker, postDateTextMarker, postBodyMarker, buildVersionMarker,
            postImageUrlMarker, postImageAltMarker,
        ).forEach { marker ->
                if (!rawTemplate.contains(marker)) {
                    throw GradleException("${postTemplate.name} is missing the $marker marker")
                }
            }

        val postsDir = out.resolve("blog").apply { mkdirs() }
        posts.forEach { (date, title, body) ->
            val url = "$baseUrl/blog/$date"
            // shared links preview the post's first image, or the profile photo if it has none
            val image = SimpleMarkdown.firstImage(body)
            val imageUrl = image?.url ?: profileImageUrl
            val imageAlt = if (image == null) profileImageAlt else image.alt.ifBlank { title }
            var page = rawTemplate
            page = page.replace(postTitleMarker, title.escapedHtml())
            page = page.replace(postTitleJsonMarker, title.escapedJson())
            page = page.replace(postDescriptionMarker, SimpleMarkdown.excerpt(body, maxLength = 160).escapedHtml())
            page = page.replace(postUrlMarker, url)
            page = page.replace(postImageUrlMarker, imageUrl.escapedXml())
            page = page.replace(postImageAltMarker, imageAlt.escapedXml())
            page = page.replace(postDateIsoMarker, date.toString())
            page = page.replace(postDateTextMarker, date.format(postDateFormat))
            page = page.replace(postBodyMarker, SimpleMarkdown.toHtml(body))
            page = page.replace(buildVersionMarker, buildVersion)
            postsDir.resolve("$date.html").writeText(page)
        }
    }

    private fun String.escapedHtml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun String.escapedJson() = replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        const val blogPostsMarker = "<!--BLOG_POSTS-->"
        const val buildVersionMarker = "<!--BUILD_VERSION-->"
        const val postTitleMarker = "<!--POST_TITLE-->"
        const val postTitleJsonMarker = "<!--POST_TITLE_JSON-->"
        const val postDescriptionMarker = "<!--POST_DESCRIPTION-->"
        const val postUrlMarker = "<!--POST_URL-->"
        const val postDateIsoMarker = "<!--POST_DATE_ISO-->"
        const val postDateTextMarker = "<!--POST_DATE_TEXT-->"
        const val postImageUrlMarker = "<!--POST_IMAGE_URL-->"
        const val postImageAltMarker = "<!--POST_IMAGE_ALT-->"
        const val profileImageUrl = "https://res.cloudinary.com/dclcigdkv/image/upload/v1754918266/profile_penrh9.webp"
        const val profileImageAlt = "Portrait of Jason Toms"
        const val postBodyMarker = "<!--POST_BODY-->"
        val postDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)
    }
}
