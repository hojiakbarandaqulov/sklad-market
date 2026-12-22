package org.example.ai.autofill;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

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
        var api = spy(new SellerDirectories("", new ObjectMapper()));
        assertThat(api.companies("example", "uz").enabled()).isFalse();
        verify(api, never()).fetch(anyString(), anyBoolean());
    }

    private static SellerDirectories fake(String body) throws Exception {
        var api = spy(new SellerDirectories("test-only", new ObjectMapper()));
        var response = mock(Connection.Response.class);
        when(response.statusCode()).thenReturn(200);
        when(response.bodyAsBytes()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        doReturn(response).when(api).fetch(anyString(), anyBoolean());
        return api;
    }

    @Test
    void orginfoUsesOneRequestAndProjectsOnlyBuyerFields() throws Exception {
        var api = fake("""
                {"items":[{"tin":123456789,"name":{"uz":"Qog'oz","ru":"Бумага"},"address":"ignored"}]}
                """);
        var results = api.companies("A & B", "uz");
        assertThat(results.items()).containsExactly(new SellerDirectories.Company("Qog'oz", "123456789", null, ""));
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
    @EnabledIfEnvironmentVariable(named="CHECK_PUBLIC_CATALOGS", matches="true")
    void publicPaperExample() throws Exception {
        var api = new SellerDirectories("", new ObjectMapper());
        assertThat(api.mxik("Бумага", false)).isNotEmpty();
        assertThat(api.related("enkt", "17.12.14.109-00001", "ru")).extracting(CodeOption::code)
                .contains("17.12.14.0", "4802540001");
    }
}
