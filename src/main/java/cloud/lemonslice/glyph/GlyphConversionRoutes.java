// SPDX-License-Identifier: MIT
package cloud.lemonslice.glyph;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/** Stateless, read-only JSON API. Never creates a session or stores submitted text. */
@Component
public final class GlyphConversionRoutes {
    private static final ObjectMapper JSON=new ObjectMapper(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
        .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final GlyphConversionService conversion;
    public GlyphConversionRoutes(GlyphConversionService conversion){this.conversion=conversion;}
    @Bean public RouterFunction<ServerResponse> glyphConversionWeb(){return RouterFunctions.route().POST("/apis/api.glyphlens.lemonslice.cloud/v1alpha1/convert",this::convert).build();}
    private Mono<ServerResponse> convert(ServerRequest request){
        return Mono.defer(()->{
            if(request.headers().contentType().filter(MediaType.APPLICATION_JSON::isCompatibleWith).isEmpty())return Mono.error(new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,"请使用 application/json"));
            return DataBufferUtils.join(request.bodyToFlux(org.springframework.core.io.buffer.DataBuffer.class),524288).map(buffer->{
                try{var bytes=new byte[buffer.readableByteCount()];buffer.read(bytes);var value=JSON.readTree(bytes);if(value==null)throw UnicodeInput.invalid("请提供 JSON 文本参数");return value;}catch(Exception error){throw UnicodeInput.invalid("JSON 格式有误");}finally{DataBufferUtils.release(buffer);}
            }).switchIfEmpty(Mono.error(UnicodeInput.invalid("请提供 JSON 文本参数"))).flatMap(conversion::convert).flatMap(result->json(200,result));
        }).onErrorResume(error->{
            int status=error instanceof ResponseStatusException problem?problem.getStatusCode().value():error instanceof DataBufferLimitException?413:503;
            String message=error instanceof ResponseStatusException problem?problem.getReason():status==413?"请求正文最多 512 KiB":"字镜转换暂不可用，请稍后重试";
            return json(status,Map.of("schemaVersion",1,"message",message));
        });
    }
    private static Mono<ServerResponse> json(int status,Object value){
        try{var response=ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore());if(status==429)response.header("Retry-After","1");return response.bodyValue(JSON.writeValueAsBytes(value));}
        catch(Exception error){return Mono.error(error);}
    }
}
