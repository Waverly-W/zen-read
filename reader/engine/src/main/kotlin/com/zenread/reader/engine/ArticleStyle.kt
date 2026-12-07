package com.zenread.reader.engine

/**
 * The newspaper-like layout of web articles (docs/feeds.md §17), passed to foliate-js as custom
 * CSS on top of the reader's own rules, which is why most declarations need `!important`.
 *
 * It styles the page head `ArticleEpub` writes (`header.article-header` with `.kicker`, `h1`,
 * `.byline` and `.source`; older saved articles have one `.byline` with author · site · date)
 * and the cleaned body: headings, quotes, figures, lists, tables and rules.
 *
 * The headline stays in a serif face and the small print (kicker, byline, captions) in a sans
 * face whatever body font is chosen, like a newspaper. Colors come from the reading theme: the
 * accent is the reader's link color, secondary text is the text color at reduced opacity.
 */
object ArticleStyle {
    private const val ACCENT = "rgb(167, 96, 52)"
    private const val SERIF = "'Noto Serif CJK SC', 'Noto Serif SC', 'Source Han Serif SC', 'Noto Serif', serif"
    private const val SANS = "'Noto Sans CJK SC', 'Noto Sans SC', Roboto, sans-serif"

    val CSS: String = """
        body {
            max-width: 42em !important;
            margin-left: auto !important;
            margin-right: auto !important;
        }

        header.article-header {
            margin: 0 0 1.8em !important;
            padding: 0 0 1.1em !important;
            border-bottom: 1px solid rgba(128, 128, 128, 0.35) !important;
            text-align: start !important;
        }
        header.article-header p {
            text-indent: 0 !important;
            text-align: start !important;
        }
        header.article-header .kicker,
        header.article-header .kicker *,
        header.article-header .byline,
        header.article-header .byline *,
        header.article-header .source,
        header.article-header .source *,
        figcaption,
        figcaption * {
            font-family: $SANS !important;
        }
        header.article-header h1,
        header.article-header h1 * {
            font-family: $SERIF !important;
        }
        header.article-header .kicker {
            font-size: 0.75em !important;
            line-height: 1.4 !important;
            font-weight: 600 !important;
            letter-spacing: 0.08em !important;
            text-transform: uppercase !important;
            color: $ACCENT !important;
            margin: 0 0 0.7em !important;
        }
        header.article-header h1 {
            font-size: 1.9em !important;
            line-height: 1.3 !important;
            font-weight: 700 !important;
            letter-spacing: -0.01em !important;
            text-align: start !important;
            margin: 0 0 0.6em !important;
        }
        header.article-header .byline {
            font-size: 0.82em !important;
            line-height: 1.5 !important;
            margin: 0 !important;
            opacity: 0.75 !important;
        }
        header.article-header .byline .author {
            font-weight: 600 !important;
        }
        header.article-header .source {
            font-size: 0.78em !important;
            line-height: 1.5 !important;
            margin: 0.4em 0 0 !important;
        }
        header.article-header .source a:link,
        header.article-header .source a:visited {
            color: inherit !important;
            opacity: 0.6 !important;
            text-decoration: none !important;
        }

        p, li, dd {
            text-align: start !important;
            text-indent: 0 !important;
        }

        h2, h3, h4, h5, h6,
        h2 *, h3 *, h4 *, h5 *, h6 * {
            font-family: $SERIF !important;
        }
        h2, h3, h4, h5, h6 {
            font-weight: 700 !important;
            text-align: start !important;
            text-indent: 0 !important;
            letter-spacing: -0.005em !important;
        }
        h1:not(header h1) { font-size: 1.5em !important; line-height: 1.35 !important; margin: 1.8em 0 0.6em !important; }
        h2 { font-size: 1.35em !important; line-height: 1.4 !important; margin: 1.8em 0 0.6em !important; }
        h3 { font-size: 1.15em !important; line-height: 1.45 !important; margin: 1.5em 0 0.5em !important; }
        h4, h5, h6 { font-size: 1em !important; line-height: 1.5 !important; margin: 1.3em 0 0.4em !important; }

        blockquote {
            margin: 1.4em 0 !important;
            padding: 0.1em 0 0.1em 1em !important;
            border-left: 3px solid $ACCENT !important;
        }
        blockquote, blockquote p {
            opacity: 0.85;
        }
        blockquote p {
            margin: 0.5em 0 !important;
        }

        figure {
            margin: 1.6em 0 !important;
        }
        img {
            display: block;
            max-width: 100% !important;
            height: auto !important;
            margin: 1.2em auto !important;
            border-radius: 4px;
        }
        figure img {
            margin: 0 auto !important;
        }
        figcaption {
            font-size: 0.78em !important;
            line-height: 1.5 !important;
            text-align: center !important;
            text-indent: 0 !important;
            margin: 0.6em 0 0 !important;
            opacity: 0.65;
        }

        ul, ol {
            padding-left: 1.4em !important;
            margin: 0.8em 0 !important;
        }
        li {
            margin: 0.3em 0 !important;
        }

        hr {
            border: 0 !important;
            border-top: 1px solid rgba(128, 128, 128, 0.45) !important;
            width: 4em !important;
            margin: 2em auto !important;
        }

        table {
            display: block !important;
            overflow-x: auto !important;
            font-size: 0.88em !important;
            margin: 1.2em 0 !important;
        }

        a:link, a:visited {
            text-decoration: underline !important;
            text-decoration-thickness: 1px !important;
            text-underline-offset: 0.18em !important;
        }
    """.trimIndent()
}
