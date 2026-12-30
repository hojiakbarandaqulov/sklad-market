package org.example.ai.autofill;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProductReferenceTest {
    private final ProductReference catalog = new ProductReference();

    ProductReferenceTest() throws IOException { }

    private List<String> names(String input) {
        return catalog.names(input).stream().map(CodeOption::name).toList();
    }

    @Test
    void suggestsProductNamesWhileTheWordIsStillBeingTyped() {
        assertTrue(names("крес").contains("Кресло офисное"));
        assertTrue(names("kom").contains("Ko‘mir"), "Uzbek names come from the bilingual catalogue");
        assertEquals("Насос центробежный", names("насосы центр").getFirst());
        var chair = catalog.names("Кресло офис").getFirst();
        assertEquals("enkt", chair.field());
        assertEquals("31.01.11.150-00006", chair.code());
    }

    @Test
    void eitherAlphabetFindsTheProduct() {
        assertTrue(names("kreslo").contains("Кресло офисное"));
        assertTrue(names("ofis kreslo").contains("Кресло офисное"));
        assertTrue(names("ғишт").contains("Lego g‘isht"));
        assertTrue(names("қоғоз").stream().anyMatch(name -> name.toLowerCase().contains("qog‘oz")));
        assertEquals("Stullar", names("stul").getFirst(), "the catalogue's \"all kinds\" note is not part of a name");
        assertTrue(names("цем").stream().allMatch(name -> name.toLowerCase().contains("цем")), "Russian lists stay Russian");
    }

    @Test
    void uzbekCatalogueNamesHaveARussianTwin() {
        assertEquals("Кожаные перчатки", catalog.russian("charm qo'lqoplar").orElseThrow());
        assertEquals("Кожаные перчатки", catalog.russian("чарм қўлқоплар").orElseThrow());
        assertTrue(catalog.russian("Shakar").orElseThrow().startsWith("Сахар"));
        assertTrue(catalog.russian("Кресло офисное").isEmpty());
    }

    @Test
    void uzbekModePrefersUzbekNamesAndRanksEverydayProductsFirst() {
        var non = catalog.names("non", true).stream().map(CodeOption::name).toList();
        assertEquals("Yopgan non", non.getFirst());
        assertFalse(non.contains("Nonacog alfa"));

        var shakar = catalog.names("shakar", true).stream().map(CodeOption::name).toList();
        assertEquals("Shakar", shakar.getFirst());

        var sement = catalog.names("sement", true).stream().map(CodeOption::name).toList();
        assertTrue(sement.contains("Portlandsement"));
        assertTrue(sement.stream().noneMatch(name -> name.chars().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.CYRILLIC)),
                "when 8 Uzbek names match, Russian names should not pollute the Uzbek list");

        var gisht = catalog.names("ғишт", true).stream().map(CodeOption::name).toList();
        assertTrue(gisht.contains("Keramik g‘isht"));

        var kreslo = catalog.names("kreslo", true).stream().map(CodeOption::name).toList();
        assertTrue(kreslo.getFirst().toLowerCase().contains("kreslo"));
        assertTrue(kreslo.contains("Кресло офисное"), "sparse Uzbek matches still fall back to Russian ENKT");
    }

    @Test
    void localSearchMatchesUzbekInBothAlphabets() {
        assertFalse(catalog.search("ғишт", true).isEmpty());
        assertFalse(catalog.search("қоғоз", true).isEmpty());
        assertTrue(catalog.search("sement", true).stream().anyMatch(opt -> opt.code().startsWith("23.51")));
        assertTrue(catalog.search("kreslo", true).stream().anyMatch(opt -> opt.code().startsWith("31.0")));
    }

    @Test
    void suggestionsAreShortUniqueAndNeedEveryWord() {
        for (String input : List.of("кре", "труб", "каб")) {
            var found = names(input);
            assertEquals(8, found.size());
            assertEquals(8, found.stream().map(String::toLowerCase).distinct().count());
        }
        assertTrue(names("ab").isEmpty());
        assertTrue(names("'''").isEmpty());
        assertTrue(names("кресло qwertyuiop").isEmpty());
    }
}
