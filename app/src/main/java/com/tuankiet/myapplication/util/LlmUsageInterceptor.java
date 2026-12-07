package com.tuankiet.myapplication.util;

import com.google.gson.*;
import com.tuankiet.myapplication.model.*;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import okhttp3.*;
import okio.*;

/** Observes only provider POST responses; never buffers prompts, headers or generated content in storage. */
public final class LlmUsageInterceptor implements Interceptor {
    private final Consumer<LlmUsageEvent> recorder;
    public LlmUsageInterceptor(Consumer<LlmUsageEvent> recorder){this.recorder=recorder;}
    @Override public Response intercept(Chain chain) throws IOException {
        Request request=chain.request();
        String host=request.url().host(),provider=null,model="unknown";
        if("POST".equals(request.method())) {
            if(host.equals("generativelanguage.googleapis.com")) {
                provider=LLMConfig.PROVIDER_GEMINI;
                String path=request.url().encodedPath();int start=path.indexOf("/models/");
                if(start>=0){model=path.substring(start+8);int colon=model.indexOf(':');if(colon>=0)model=model.substring(0,colon);}
            } else if(host.equals("api.groq.com"))provider=LLMConfig.PROVIDER_GROQ;
            else if(host.equals("openrouter.ai"))provider=LLMConfig.PROVIDER_OPENROUTER;
        }
        if(provider==null)return chain.proceed(request);
        if(!LLMConfig.PROVIDER_GEMINI.equals(provider)&&request.body()!=null) {
            Buffer json=new Buffer();request.body().writeTo(json);
            try{model=JsonParser.parseString(json.readUtf8()).getAsJsonObject().get("model").getAsString();}
            catch(RuntimeException ignored){}
        }
        LlmUsageEvent event=new LlmUsageEvent(provider,model);
        AtomicBoolean saved=new AtomicBoolean();
        Consumer<String> finish=outcome->{
            if(saved.compareAndSet(false,true)) {
                event.outcome=outcome;event.timestamp=System.currentTimeMillis();
                recorder.accept(event);
            }
        };
        final Response response;
        try {response=chain.proceed(request);event.httpStatus=response.code();}
        catch(IOException e){finish.accept("network_error");throw e;}
        ResponseBody body=response.body();
        if(body==null){finish.accept("no_body");return response;}
        boolean sse=body.contentType()!=null&&body.contentType().toString().contains("text/event-stream");
        BufferedSource source=Okio.buffer(new ForwardingSource(body.source()) {
            private final Buffer pending=new Buffer();
            private boolean oversized;
            private void parse(String text) {
                try{event.accept(JsonParser.parseString(text).getAsJsonObject());}catch(RuntimeException ignored){}
            }
            private void complete(String outcome) {
                if(!sse&&!oversized)parse(pending.readUtf8());
                else if(sse&&pending.size()>0){String last=pending.readUtf8().trim();if(last.startsWith("data:"))parse(last.substring(5).trim());}
                finish.accept(outcome);
            }
            @Override public long read(Buffer sink,long byteCount) throws IOException {
                try {
                    long before=sink.size(),count=super.read(sink,byteCount);
                    if(count<0){complete(response.isSuccessful()?"success":"http_error");return count;}
                    if(!oversized) {
                        sink.copyTo(pending,before,count);
                        if(sse) {
                            long newline;
                            while((newline=pending.indexOf((byte)'\n'))>=0) {
                                String line=pending.readUtf8(newline);pending.skip(1);line=line.trim();
                                if(line.startsWith("data:"))parse(line.substring(5).trim());
                            }
                        }
                        if(pending.size()>1024*1024){pending.clear();oversized=true;}
                    }
                    return count;
                } catch(IOException e){complete("interrupted");throw e;}
            }
            @Override public void close() throws IOException {
                try{super.close();}finally{complete("closed_early");}
            }
        });
        return response.newBuilder().body(new ResponseBody() {
            @Override public MediaType contentType(){return body.contentType();}
            @Override public long contentLength(){return body.contentLength();}
            @Override public BufferedSource source(){return source;}
        }).build();
    }
}
