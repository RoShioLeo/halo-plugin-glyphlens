// SPDX-License-Identifier: MIT
package cloud.lemonslice.glyph;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

class GlyphConversionTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final StoreFixture fixture=new StoreFixture();
    private final GlyphStore glyphs=new GlyphStore(fixture.documents,new GlyphCatalog(Map.of("乾",List.of("干","乾"),"沒",List.of("没")),Map.of()));
    private final LexiconStore lexicon=new LexiconStore(fixture.documents,glyphs,new LexiconCatalog(List.of()));
    private final GlyphConversionService service=new GlyphConversionService(glyphs,lexicon);
    private final WebTestClient http=WebTestClient.bindToRouterFunction(new GlyphConversionRoutes(service).glyphConversionWeb()).build();
    private Map<String,Object> convert(String text){return service.convert(JSON.valueToTree(Map.of("text",text))).block();}

    @Test void serverMatchesTheBrowserEngineForEveryBundledMappingAndContext() throws Exception {
        try(var stream=getClass().getResourceAsStream("/conversion-parity.json")){
            assertNotNull(stream);int checked=0;
            for(var group:JSON.readTree(stream)){
                Map<String,List<String>> dictionary=JSON.convertValue(group.path("dictionary"),new TypeReference<>(){});
                List<LexiconStore.PublicRule> rules=JSON.convertValue(group.path("rules"),new TypeReference<>(){});
                var engine=new GlyphConversionEngine(dictionary,rules);
                for(var row:group.path("cases")){assertEquals(row.path("expected").asText(),engine.convert(row.path("input").asText(),row.path("mode").asText()),()->row.toString());checked++;}
            }
            assertTrue(checked>400);
        }
    }
    @Test void conversionIsReadOnlyAndReloadsDictionaryAndLexiconRevisions() {
        assertEquals("干坤干燥没",convert("乾坤乾燥沒").get("text"));
        assertTrue(fixture.resources.isEmpty());
        lexicon.save(new LexiconStore.Request(null,"乾","乾",List.of("乾坤"),"",true,null),"owner").block();
        var changed=convert("乾坤乾燥沒");assertEquals("乾坤干燥没",changed.get("text"));assertEquals(0L,changed.get("lexiconRevision"));
        glyphs.change(new GlyphStore.Change("乾","disable",null,"",null,false),"owner").block();
        var disabled=convert("乾坤乾燥沒");assertEquals("乾坤乾燥没",disabled.get("text"));assertEquals(0L,disabled.get("dictionaryRevision"));
        verify(fixture.client,times(2)).create(any());verify(fixture.client,never()).update(any());
    }
    @Test void anonymousStatelessBatchUsesOneSnapshotAndReturnsRevisionMetadata() {
        http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
            .bodyValue(Map.of("texts",List.of("乾","沒","🙂\n乾"),"mode","one2many")).exchange()
            .expectStatus().isOk().expectHeader().valueEquals("Cache-Control","no-store").expectHeader().doesNotExist("Set-Cookie")
            .expectBody().jsonPath("$.schemaVersion").isEqualTo(1).jsonPath("$.texts[0]").isEqualTo("【干|乾】")
            .jsonPath("$.texts[1]").isEqualTo("没").jsonPath("$.texts[2]").isEqualTo("🙂\n【干|乾】");
        assertTrue(fixture.resources.isEmpty());
    }
    @Test void validatesTypeModeMalformedDuplicateAndTrailingJsonWithoutLeakingErrors() {
        for(String body:List.of("{}","[]","null"," ","{","{\"text\":0}","{\"text\":\"x\",\"texts\":[\"y\"]}","{\"texts\":[]}","{\"texts\":[null]}","{\"text\":\"x\",\"mode\":\"review\"}","{\"text\":\"x\",\"extra\":1}","{\"text\":\"x\",\"text\":\"y\"}","{\"text\":\"x\"}{}","{\"text\":\"\\ud800\"}")){
            http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON).bodyValue(body).exchange().expectStatus().isBadRequest().expectBody().jsonPath("$.message").isNotEmpty();
        }
        http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.TEXT_PLAIN).bodyValue("text").exchange().expectStatus().isEqualTo(415);
        http.get().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").exchange().expectStatus().isNotFound();
        assertTrue(fixture.resources.isEmpty());
    }
    @Test void enforcesUnicodeBatchAndTransportBounds() {
        http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON).bodyValue(Map.of("text","𠀀".repeat(65536))).exchange().expectStatus().isOk();
        for(Object input:List.of(Map.of("text","一".repeat(65537)),Map.of("texts",List.of("一".repeat(40000),"二".repeat(40000))))){
            http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON).bodyValue(input).exchange().expectStatus().isEqualTo(413);
        }
        http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON).bodyValue(Map.of("texts",java.util.Collections.nCopies(129,""))).exchange().expectStatus().isBadRequest();
        http.post().uri("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert").contentType(org.springframework.http.MediaType.APPLICATION_JSON).bodyValue(" ".repeat(524289)).exchange().expectStatus().isEqualTo(413);
    }
    @Test void boundsCandidateExpansionAndConcurrentRequests() {
        var values=new ArrayList<String>();for(int i=0;i<30;i++)values.add(String.valueOf((char)('一'+i)));
        var engine=new GlyphConversionEngine(Map.of("乾",values),List.of());
        assertEquals(413,assertThrows(ResponseStatusException.class,()->engine.convert("乾".repeat(30000),"one2many")).getStatusCode().value());
        var blockedGlyphs=mock(GlyphStore.class);when(blockedGlyphs.snapshot()).thenReturn(Mono.never());
        var blocked=new GlyphConversionService(blockedGlyphs,lexicon);var requests=new ArrayList<reactor.core.Disposable>();
        try{
            for(int i=0;i<4;i++)requests.add(blocked.convert(JSON.valueToTree(Map.of("text","x"))).subscribe());
            assertEquals(429,assertThrows(ResponseStatusException.class,()->blocked.convert(JSON.valueToTree(Map.of("text","x"))).block()).getStatusCode().value());
        }finally{requests.forEach(reactor.core.Disposable::dispose);}
        var next=blocked.convert(JSON.valueToTree(Map.of("text","x"))).subscribe();next.dispose();
    }
}
