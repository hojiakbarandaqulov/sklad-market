package org.example.ai.autofill;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SellerDirectoriesTest {
    @Test
    void localCatalogKeepsLeadingZerosAndAmbiguousLinks() throws Exception {
        var catalog = new ProductReference();
        assertThat(catalog.search("Бумага форматная белая", false).getFirst().code()).isEqualTo("17.12.14.109-00001");
        assertThat(catalog.search("qog'oz", true)).anyMatch(row -> row.field().equals("skp"));
        assertThat(catalog.byMxik("04805001002", false)).isEmpty();
        assertThat(catalog.byMxik("04805001002000000", false)).extracting(CodeOption::code)
                .contains("17.12.42.0", "17.12.59.0");
        assertThat(catalog.search("   ---", true)).isEmpty();
    }

    @Test
    void delayedResponseBodyUsesTheNormalRetryPath() {
        var response = mock(Connection.Response.class);
        var timeout = new java.net.SocketTimeoutException();
        when(response.bodyAsBytes()).thenThrow(new java.io.UncheckedIOException(timeout));
        assertThatThrownBy(() -> SellerDirectories.buffer(response)).isSameAs(timeout);
    }

    @Test
    void noKeyDoesNotMakeAnOrginfoRequest() throws Exception {
        var api = spy(new SellerDirectories("", false, new ObjectMapper()));
        assertThat(api.companies("example", "uz").enabled()).isFalse();
        verify(api, never()).fetch(anyString(), anyBoolean());
    }

    private static SellerDirectories fake(String body) throws Exception {
        var api = spy(new SellerDirectories("test-only", false, new ObjectMapper()));
        var response = mock(Connection.Response.class);
        when(response.statusCode()).thenReturn(200);
        when(response.bodyAsBytes()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        doReturn(response).when(api).fetch(anyString(), anyBoolean());
        return api;
    }

    @Test
    void orginfoUsesOneRequestAndProjectsOnlyBuyerFields() throws Exception {
        var api = fake("""
                {"items":[{"tin":123456789,"name":{"uz":"Qog'oz","ru":"Бумага"},"address":"Tashkent"}]}
                """);
        var results = api.companies("A & B", "uz");
        assertThat(results.items()).containsExactly(new SellerDirectories.Company("Qog'oz", "123456789", null, "", "Tashkent"));
        verify(api).fetch("https://developers.orginfo.uz/v1/organizations?q=A+%26+B&page_size=5", true);
        var detail = fake("""
                {"tin":123456789,"name":{"uz":"Test"},"phone":"+998901234567"}
                """);
        assertThat(detail.companies("123456789", "ru").items().getFirst().phone()).isEqualTo("+998901234567");
        assertThat(detail.companies("987654321", "ru").items()).isEmpty();
    }

    @Test
    void soliqRejectsPartialCodesAndCachesCompleteResults() throws Exception {
        var api = fake("""
                {"success":true,"data":[{"mxikCode":"04802001006","name":"Group"},
                {"mxikCode":"04802001006000000","name":"Paper","recommendedUnitsName":"dona"}]}
                """);
        assertThat(api.mxik("paper", true)).containsExactly(
                new CodeOption("mxik","04802001006000000","Paper","Tasnif Soliq","dona"));
        api.mxik("paper", true);
        verify(api).fetch(contains("lang=uz_latn&search=paper"), eq(false));
    }

    @Test
    void everydayNamesFindTheProductWithoutExactCatalogWording() throws Exception {
        var catalog = new ProductReference();
        for (var example : Map.of("Бумага А4", "17.12", "Цемент М400", "23.51", "Стулья офисные", "31.0",
                "Кабель ВВГнг 3х2,5", "27.32", "Насосы", "28.13").entrySet()) {
            assertThat(catalog.search(example.getKey(), false)).as(example.getKey())
                    .anyMatch(item -> item.code().startsWith(example.getValue()));
        }
        assertThat(catalog.search("zzzzqq", false)).isEmpty();
        assertThat(SearchWords.similar("картон", "картофель")).isFalse();
    }

    @Test
    void publicCompanyPageProjectsBuyerFieldsWithActiveCompaniesFirst() {
        var page = Jsoup.parse("""
            <a class="og-card" href="/ru/organization/a/"><span class="text-success">201090041</span>
              <span class="text-danger">Ликвидирована</span><div class="card-body"><h6 class="card-title">Old</h6><p><img src="/img/location.svg">Jizzax</p></div></a>
            <a class="og-card" href="/ru/organization/b/"><span class="text-success">310161998</span>
              <div class="card-body"><h6 class="card-title">Active</h6><p><img src="/img/location.svg">Toshkent</p></div></a>
            <a class="og-card" href="/ru/organization/d/"><span class="text-success">305511784</span>
              <div class="card-body"><h6 class="card-title">Founder</h6><p><img src="/img/tab_organizations.svg">Other</p></div></a>
            <a class="og-card" href="/ru/trademark/c/"><span>310161999</span><h6 class="card-title">Brand</h6></a>
            """);
        assertThat(SellerDirectories.publishedCompanies(page, "test", false)).containsExactly(
                new SellerDirectories.Company("Active", "310161998", null, "", "Toshkent"),
                new SellerDirectories.Company("Old", "201090041", null, "Ликвидирована", "Jizzax"));
        assertThat(SellerDirectories.publishedCompanies(page, "310161998", true)).hasSize(1);
    }

    @Test
    void publicPageIsLeftAloneAfterItLimitsRequests() throws Exception {
        var api = spy(new SellerDirectories("", true, new ObjectMapper()));
        var limited = mock(Connection.Response.class);
        when(limited.statusCode()).thenReturn(429);
        doReturn(limited).when(api).fetch(anyString(), eq(false));
        assertThatThrownBy(() -> api.companies("artel", "ru")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> api.companies("korzinka", "ru")).isInstanceOf(IOException.class);
        verify(api, times(1)).fetch(anyString(), eq(false));
    }

    @Test
    void paidApiIsUsedForAnExactTaxIdOnlyAndFallsBackToThePublicPage() throws Exception {
        var api = spy(new SellerDirectories("key", true, new ObjectMapper()));
        var page = mock(Connection.Response.class);
        when(page.statusCode()).thenReturn(200);
        when(page.parse()).thenReturn(Jsoup.parse(""));
        doReturn(page).when(api).fetch(anyString(), eq(false));
        doThrow(new IOException()).when(api).fetch(anyString(), eq(true));
        assertThat(api.companies("example", "ru").enabled()).isTrue();
        verify(api, never()).fetch(anyString(), eq(true));
        assertThat(api.companies("123456789", "ru").items()).isEmpty();
        api.companies("123456789", "ru");
        verify(api).fetch(anyString(), eq(true));
    }

    @Test
    void descriptionReturnsRankedCodesWithFullMxikOnly() throws Exception {
        var api = fake("""
                {"success":true,"data":[{"mxikCode":"04802001006000000","name":"Paper","recommendedUnitsName":"dona"},
                {"mxikCode":"01806001008007001","name":"Chocolate"}]}
                """);
        doReturn(new ObjectMapper().readTree("""
                {"enkt":{"codes":[{"code":"17.12.14.109-00001","name":"Paper"},{"code":"bad","name":"Bad"}]},
                "tnved":{"codes":[{"code":"4802562000","name":"Paper"}]},"skp":{"codes":[{"code":"17.12.14.0","name":"Paper"}]},
                "ikpu":{"codes":[{"code":"04802001006","name":"Group"}]}}
                """)).when(api).describe(anyString(), anyBoolean());
        assertThat(api.suggest("paper", false)).extracting(CodeOption::code).containsExactly(
                "17.12.14.109-00001", "4802562000", "17.12.14.0", "04802001006000000");
    }

    @Test
    void fallbackDropsUnrelatedFuzzyMatches() throws Exception {
        var api = fake("""
                {"success":true,"data":[{"mxikCode":"01806001008007001","name":"Шоколад плиточный А4"},
                {"mxikCode":"04802001006000000","name":"Форматная бумага"}]}
                """);
        assertThat(api.mxikByName("Бумага А4", false)).extracting(CodeOption::name).containsExactly("Форматная бумага");
        verify(api).fetch(endsWith("&search=" + java.net.URLEncoder.encode("бумага", StandardCharsets.UTF_8)), eq(false));
    }

    @Test
    void associationRequiresExactAnchorAndFullLength() throws Exception {
        var html = Jsoup.parse("""
            <section data-testid="anchor"><h2 id="anchor-code">17.12.14.109-00001</h2></section>
            <section data-testid="block-tnved"><ul>
            <li><a href="/ru?code=4802&amp;type=tnved">4802</a><span>group</span></li>
            <li><a href="/ru?code=4802540001&amp;type=tnved">4802540001</a><span>paper</span></li>
            </ul></section>
            """);
        assertThat(SellerDirectories.relatedOptions(html, "17.12.14.109-00001")).extracting(CodeOption::code)
                .containsExactly("4802540001");
        assertThatThrownBy(() -> SellerDirectories.relatedOptions(html, "12.12.14.109-00001"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void uzbekEnktRegistryReturnsOfficialLatinNamesCachesResultsAndRemembersRussianTwin() throws Exception {
        var api = fake("""
                {"items":[
                  {"code":"31.01","leaf":false,"names":{"ru":"Мебель","oz":"Mebel"}},
                  {"code":"31.01.11.150-00006","leaf":true,"names":{"ru":"Кресло офисное","oz":"Ofis\u00A0kreslosi"}},
                  {"code":"13.92.24.130-00001","leaf":true,"names":{"ru":"Кресло-мешок","oz":"Qop-kreslo"}},
                  {"code":"31.01.12.110-00002","leaf":true,"names":{"ru":"Стол офисный","oz":"Ofis stoli"}}
                ]}
                """);
        var found = api.enktNames("ofis kres");
        assertThat(found).extracting(CodeOption::code, CodeOption::name)
                .containsExactly(tuple("31.01.11.150-00006", "Ofis kreslosi"));
        assertThat(api.russianTwin("Ofis kreslosi")).contains("Кресло офисное");
        api.enktNames("ofis kres");
        verify(api, times(1)).fetch(contains("/api/v1/registries/enkt/search?q=ofis+kres"), eq(false));
        assertThat(api.enktNames("kre")).isEmpty();
    }

    @Test
    void uzbekEnktRegistryFailsOpenAndBacksOffOnRateLimit() throws Exception {
        var api = spy(new SellerDirectories("", false, new ObjectMapper()));
        var limited = mock(Connection.Response.class);
        when(limited.statusCode()).thenReturn(429);
        doReturn(limited).when(api).fetch(anyString(), eq(false));
        assertThat(api.enktNames("stul")).isEmpty();
        assertThat(api.enktNames("kreslo")).isEmpty();
        verify(api, times(1)).fetch(anyString(), eq(false));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="CHECK_PUBLIC_CATALOGS", matches="true")
    void publicPaperExample() throws Exception {
        var api = new SellerDirectories("", false, new ObjectMapper());
        assertThat(api.mxik("Бумага", false)).isNotEmpty();
        assertThat(api.suggest("Бумага А4", false)).extracting(CodeOption::field).contains("enkt", "mxik", "tnved", "skp");
        assertThat(new SellerDirectories("", true, new ObjectMapper()).companies("310161998", "ru").items()).hasSize(1);
        assertThat(api.related("enkt", "17.12.14.109-00001", "ru")).extracting(CodeOption::code)
                .contains("17.12.14.0", "4802540001");
    }
}
