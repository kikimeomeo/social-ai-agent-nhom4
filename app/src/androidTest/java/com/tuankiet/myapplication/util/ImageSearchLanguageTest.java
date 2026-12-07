package com.tuankiet.myapplication.util;

import androidx.test.core.app.ApplicationProvider;
import com.tuankiet.myapplication.model.SocialPlatform;
import java.io.*;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

public class ImageSearchLanguageTest {
    private final List<File> files=new ArrayList<>();
    @After public void cleanup(){for(File file:files)file.delete();}
    private WebImageSearch.Result result(String prefix,int count) {
        WebImageSearch.Result result=new WebImageSearch.Result();
        for(int i=0;i<count;i++) {
            WebImageSearch.Candidate image=new WebImageSearch.Candidate();
            image.imageUrl="https://example.com/"+prefix+i+".jpg";image.provider="Google Images";
            result.images.add(image);
        }
        return result;
    }
    private String download(android.content.Context context,String url,long timeout)throws IOException {
        File file=File.createTempFile("search-language-",".jpg",context.getCacheDir());files.add(file);
        return android.net.Uri.fromFile(file).toString();
    }
    @Test public void vietnameseIsSearchedFirstAndEnglishFillsMissingImagesBeforeBing()throws Exception {
        List<String> calls=new ArrayList<>();
        PostIllustrationGenerator.GeneratedIllustration image=WebImageService.find(ApplicationProvider.getApplicationContext(),
                "Nhà giam hạnh phúc","Generated text must not replace user input",SocialPlatform.FACEBOOK,"Happy prison",0,Collections.emptyList(),
                (context,query,page,excluded,provider,timeout)->{
                    calls.add(provider+":"+query);
                    return query.equals("Nhà giam hạnh phúc")?result("vi",1):result("en",3);
                },this::download);
        assertEquals(Arrays.asList("0:Nhà giam hạnh phúc","0:Happy prison"),calls);
        assertEquals(3,image.imageOptions.size());assertEquals("Happy prison",image.imagePrompt);
    }
    @Test public void enoughVietnameseImagesDoNotTriggerEnglishOrOtherProviders()throws Exception {
        List<String> calls=new ArrayList<>();
        WebImageService.find(ApplicationProvider.getApplicationContext(),"Nhà giam hạnh phúc","",SocialPlatform.FACEBOOK,
                "Happy prison",0,Collections.emptyList(),(context,query,page,excluded,provider,timeout)->{
                    calls.add(provider+":"+query);return result("vi",3);
                },this::download);
        assertEquals(Collections.singletonList("0:Nhà giam hạnh phúc"),calls);
    }
    @Test public void challengeSkipsAnotherLanguageOnBlockedProvider()throws Exception {
        List<String> calls=new ArrayList<>();
        WebImageService.find(ApplicationProvider.getApplicationContext(),"Nhà giam hạnh phúc","",SocialPlatform.FACEBOOK,
                "Happy prison",0,Collections.emptyList(),(context,query,page,excluded,provider,timeout)->{
                    calls.add(provider+":"+query);
                    if(provider==0){WebImageSearch.Result blocked=result("",0);blocked.attempts.add("google:login_or_captcha");return blocked;}
                    return result("bing",3);
                },this::download);
        assertEquals(Arrays.asList("0:Nhà giam hạnh phúc","1:Nhà giam hạnh phúc"),calls);
    }
    @Test public void openverseFillsAfterBothWebProvidersFailAndKeepsLicense()throws Exception {
        List<Integer> providers=new ArrayList<>();
        PostIllustrationGenerator.GeneratedIllustration image=WebImageService.find(ApplicationProvider.getApplicationContext(),
                "Cà phê","",SocialPlatform.FACEBOOK,"",0,Collections.emptyList(),(context,query,page,excluded,provider,timeout)->{
                    providers.add(provider);
                    WebImageSearch.Result response=result(provider==2?"openverse":"",provider==2?3:0);
                    if(provider<2)response.attempts.add("provider:login_or_captcha");
                    for(WebImageSearch.Candidate candidate:response.images){candidate.provider="Openverse";candidate.license="by";candidate.creator="Author";}
                    return response;
                },this::download);
        assertEquals(Arrays.asList(0,1,2),providers);assertEquals(3,image.imageOptions.size());
        assertEquals("by",image.imageOptions.get(0).license);assertEquals("Author",image.imageOptions.get(0).creator);
    }
    @Test public void selectedImageTranslatorIsCalledOnlyWhenPrimarySearchNeedsIt()throws Exception {
        java.util.concurrent.atomic.AtomicInteger translations=new java.util.concurrent.atomic.AtomicInteger();
        List<String> calls=new ArrayList<>();
        WebImageService.find(ApplicationProvider.getApplicationContext(),"Nhà giam hạnh phúc","",SocialPlatform.FACEBOOK,"",0,
                Collections.emptyList(),(context,query,page,excluded,provider,timeout)->{
                    calls.add(query);return result(query.equals("Happy prison")?"en":"vi",query.equals("Happy prison")?3:0);
                },this::download,()->{translations.incrementAndGet();return "Happy prison";});
        assertEquals(1,translations.get());assertEquals(Arrays.asList("Nhà giam hạnh phúc","Happy prison"),calls);
        translations.set(0);
        WebImageService.find(ApplicationProvider.getApplicationContext(),"Cà phê","",SocialPlatform.FACEBOOK,"",0,
                Collections.emptyList(),(context,query,page,excluded,provider,timeout)->result("vi",3),this::download,
                ()->{translations.incrementAndGet();return "Coffee";});
        assertEquals(0,translations.get());
    }
}
