// SPDX-License-Identifier: MIT
package cloud.lemonslice.glyph;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public final class GlyphConversionService {
    static final int MAX_CHARACTERS=65536,MAX_TEXTS=128;
    record Request(List<String> texts,String mode,boolean batch){}
    private record Revision(Long dictionary,Long lexicon){}
    private record Compiled(Revision revision,String version,GlyphConversionEngine engine){}
    private final GlyphStore glyphs;private final LexiconStore lexicon;
    private final Semaphore capacity=new Semaphore(4);
    private volatile Compiled cached;
    public GlyphConversionService(GlyphStore glyphs,LexiconStore lexicon){this.glyphs=glyphs;this.lexicon=lexicon;}
    static Request validate(JsonNode input){
        if(input==null||!input.isObject())throw UnicodeInput.invalid("请提供 JSON 文本参数");
        input.fieldNames().forEachRemaining(name->{if(!Set.of("text","texts","mode").contains(name))throw UnicodeInput.invalid("包含未知转换参数");});
        String mode=input.has("mode")&&input.path("mode").isTextual()?input.path("mode").asText():input.has("mode")?"":"one2one";
        if(!Set.of("one2one","one2many").contains(mode))throw UnicodeInput.invalid("候选模式须为 one2one 或 one2many");
        if(input.has("text")==input.has("texts"))throw UnicodeInput.invalid("请提供 text 或 texts 中的一种");
        var texts=new ArrayList<String>();boolean batch=input.has("texts");
        if(batch){if(!input.path("texts").isArray()||input.path("texts").isEmpty()||input.path("texts").size()>MAX_TEXTS)throw UnicodeInput.invalid("texts 须包含 1 至 128 段文本");for(var item:input.path("texts")){if(!item.isTextual())throw UnicodeInput.invalid("文本须为字符串");texts.add(item.asText());}}
        else{if(!input.path("text").isTextual())throw UnicodeInput.invalid("text 须为字符串");texts.add(input.path("text").asText());}
        long total=0;for(String text:texts){
            total+=text.codePointCount(0,text.length());if(total>MAX_CHARACTERS)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"单次转换最多 65536 个 Unicode 码点");
            for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=text.length()||!Character.isLowSurrogate(text.charAt(++i)))throw UnicodeInput.invalid("文本包含无效 Unicode");}else if(Character.isLowSurrogate(c))throw UnicodeInput.invalid("文本包含无效 Unicode");}
        }
        return new Request(List.copyOf(texts),mode,batch);
    }
    public Mono<Map<String,Object>> convert(JsonNode input){
        var request=validate(input);
        return Mono.defer(()->{
            if(!capacity.tryAcquire())return Mono.error(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"转换繁忙，请稍后重试"));
            return Mono.zip(glyphs.snapshot(),lexicon.conversionSnapshot()).flatMap(pair->Mono.fromCallable(()->{
                var dictionary=pair.getT1();var rules=pair.getT2();var revision=new Revision(dictionary.version(),rules.version());var compiled=cached;
                if(compiled==null||!compiled.revision().equals(revision))synchronized(this){
                    compiled=cached;
                    if(compiled==null||!compiled.revision().equals(revision)){
                        var mapping=glyphs.table(dictionary.value());
                        compiled=new Compiled(revision,String.valueOf(glyphs.selected(dictionary.value()).metadata().getOrDefault("version","unknown")),new GlyphConversionEngine(mapping,lexicon.conversionRules(rules.value(),mapping,dictionary.value())));cached=compiled;
                    }
                }
                var output=new ArrayList<String>();long length=0;
                for(String text:request.texts()){String converted=compiled.engine().convert(text,request.mode());length+=converted.length();if(length>1_048_576)throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,"转换结果过长，请缩短文本");output.add(converted);}
                var result=new LinkedHashMap<String,Object>();result.put("schemaVersion",1);result.put("mode",request.mode());result.put(request.batch()?"texts":"text",request.batch()?output:output.getFirst());result.put("dictionaryVersion",compiled.version());result.put("dictionaryRevision",revision.dictionary());result.put("lexiconRevision",revision.lexicon());return (Map<String,Object>)result;
            }).subscribeOn(Schedulers.boundedElastic())).doFinally(signal->capacity.release());
        });
    }
}
