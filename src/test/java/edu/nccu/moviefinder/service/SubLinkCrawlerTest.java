package edu.nccu.moviefinder.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class SubLinkCrawlerTest {
    private static final String BASE = "https://films.example.com/";

    private final SubLinkCrawler crawler = new SubLinkCrawler(5);

    @Test
    void resolvesRelativeLinks() {
        String html = "<a href='/reviews'>r</a><a href='cast.html'>c</a>";

        assertEquals(List.of("https://films.example.com/reviews", "https://films.example.com/cast.html"),
                crawler.extractLinks(html, BASE));
    }

    @Test
    void removesDuplicatesFragmentsAndTheBasePage() {
        String html = "<a href='/a'>1</a><a href='/a#top'>2</a><a href='/a'>3</a>"
                + "<a href='/'>home</a><a href='#top'>top</a>";

        assertEquals(List.of("https://films.example.com/a"), crawler.extractLinks(html, BASE));
    }

    @Test
    void keepsOnlySameHostHttpLinks() {
        String html = "<a href='https://other.example.org/x'>x</a><a href='mailto:a@example.com'>m</a>"
                + "<a href='javascript:void(0)'>j</a><a href='/ok'>ok</a>";

        assertEquals(List.of("https://films.example.com/ok"), crawler.extractLinks(html, BASE));
    }

    @Test
    void capsTheNumberOfLinks() {
        StringBuilder html = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            html.append("<a href='/p").append(i).append("'>p</a>");
        }

        assertEquals(5, crawler.extractLinks(html.toString(), BASE).size());
    }

    @Test
    void prefersLinksInsideTheArticleOverTheNavigation() {
        String html = "<nav><a href='/home'>Home</a><a href='/about'>About</a><a href='/contact'>Contact</a></nav>"
                + "<article><p>See <a href='/films/babe'>Babe</a> and <a href='/films/okja'>Okja</a>.</p></article>"
                + "<footer><a href='/sitemap'>Sitemap</a></footer>";

        assertEquals(
                List.of("https://films.example.com/films/babe", "https://films.example.com/films/okja",
                        "https://films.example.com/home", "https://films.example.com/about",
                        "https://films.example.com/contact"),
                crawler.extractLinks(html, BASE));
    }

    @Test
    void articleLinksFillTheLimitBeforeAnyNavigationLink() {
        StringBuilder html = new StringBuilder("<nav><a href='/home'>Home</a></nav><main>");
        for (int i = 0; i < 8; i++) {
            html.append("<a href='/films/").append(i).append("'>f</a>");
        }
        html.append("</main>");

        List<String> links = crawler.extractLinks(html.toString(), BASE);

        assertEquals(5, links.size());
        assertEquals("https://films.example.com/films/0", links.get(0));
        assertEquals("https://films.example.com/films/4", links.get(4));
    }

    @Test
    void menusInsideTheArticleAreNotTreatedAsContent() {
        String html = "<article><nav><a href='/tags'>Tags</a></nav>"
                + "<p><a href='/films/babe'>Babe</a></p><aside><a href='/ads'>Ad</a></aside></article>";

        assertEquals("https://films.example.com/films/babe", crawler.extractLinks(html, BASE).get(0));
    }

    @Test
    void pagesWithoutAContentRegionUseEveryLinkAsBefore() {
        String html = "<div><a href='/home'>Home</a><a href='/films/babe'>Babe</a></div>";

        assertEquals(
                List.of("https://films.example.com/home", "https://films.example.com/films/babe"),
                crawler.extractLinks(html, BASE));
    }

    @Test
    void anArticleWithoutUsableLinksFallsBackToThePage() {
        String html = "<article><p>No links here, only <a href='https://other.example.org/x'>an outside one</a>.</p></article>"
                + "<a href='/films/babe'>Babe</a>";

        assertEquals(List.of("https://films.example.com/films/babe"), crawler.extractLinks(html, BASE));
    }

    @Test
    void skipsWikiEditLinks() {
        String html = "<main><a href='/w/index.php?title=Cats&action=edit&section=1'>edit</a>"
                + "<a href='/wiki/Tom_Hooper'>Tom Hooper</a></main>";

        assertEquals(List.of("https://films.example.com/wiki/Tom_Hooper"), crawler.extractLinks(html, BASE));
    }

    @Test
    void skipsOtherPagesOfTheSameListing() {
        String base = "https://en.wikipedia.org/wiki/Category:Films_about_friendship";
        String html = "<main>"
                + "<a href='/w/index.php?title=Category:Films_about_friendship&from=A'>A</a>"
                + "<a href='/w/index.php?title=Category:Films_about_friendship&pagefrom=Stand'>next page</a>"
                + "<a href='/wiki/Category:Films_about_friendship?from=B'>B</a>"
                + "<a href='/blog/page/2/'>Older posts</a>"
                + "<a href='/blog?page=3'>3</a>"
                + "<a href='/wiki/Stand_by_Me_(film)'>Stand by Me</a>"
                + "</main>";

        assertEquals(
                List.of("https://en.wikipedia.org/wiki/Stand_by_Me_(film)"),
                crawler.extractLinks(html, base));
    }

    @Test
    void keepsOtherPostsWhenTheSiteTellsPagesApartByParameter() {
        String html = "<main><a href='/?p=200'>Another post</a></main>";

        assertEquals(
                List.of("https://films.example.com/?p=200"),
                crawler.extractLinks(html, "https://films.example.com/?p=100"));
    }

    @Test
    void skipsAuthorPolicyAndWikiHelpPages() {
        String html = "<article>"
                + "<a href='/author/jane-doe/'>Jane Doe</a>"
                + "<a href='/friendship?author=66cacb6dd321525d5d1afeb4'>More by this author</a>"
                + "<a href='/bfi-privacy-policy'>Privacy</a>"
                + "<a href='/terms-use'>Terms</a>"
                + "<a href='/wiki/Wikipedia:Verifiability'>verify</a>"
                + "<a href='/wiki/Help:Referencing_for_beginners'>help</a>"
                + "<a href='/wiki/Special:EditPage/List'>edit</a>"
                + "<a href='/wiki/Anthropomorphism'>Anthropomorphism</a>"
                + "<a href='/movie/terms-of-endearment/reviews'>Reviews</a>"
                + "</article>";

        assertEquals(
                List.of("https://films.example.com/wiki/Anthropomorphism",
                        "https://films.example.com/movie/terms-of-endearment/reviews"),
                crawler.extractLinks(html, BASE));
    }
}
