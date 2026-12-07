package com.tuankiet.myapplication.data;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.core.app.ApplicationProvider;
import com.tuankiet.myapplication.model.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebImageDraftTest {
    @Test public void selectedImageAndSourcesSurviveDatabaseReopen() {
        Context app=ApplicationProvider.getApplicationContext();
        String unique="web-images-"+UUID.randomUUID()+".db";
        Context isolated=new ContextWrapper(app) {
            @Override public java.io.File getDatabasePath(String ignored){return app.getDatabasePath(unique);}
            @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory) {
                return app.openOrCreateDatabase(unique,mode,factory);
            }
            @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory,android.database.DatabaseErrorHandler error) {
                return app.openOrCreateDatabase(unique,mode,factory,error);
            }
        };
        DatabaseHelper helper=new DatabaseHelper(isolated);
        try {
            Post post=new Post();post.setTopic("Coffee");post.setStatus(Post.STATUS_DRAFT);
            post.setImagePrompt("coffee cup");post.setImageVariantIndex(2);
            List<WebImageOption> options=new ArrayList<>();
            for(int i=0;i<3;i++) {
                WebImageOption image=new WebImageOption();image.localUri="file:///test/"+i+".jpg";
                image.imageUrl="https://example.com/"+i+".jpg";image.sourceUrl="https://example.com/source/"+i;
                image.provider="Google Images";options.add(image);
                image.creator="Test Author";image.license="by";image.licenseVersion="4.0";
                image.licenseUrl="https://creativecommons.org/licenses/by/4.0/";image.attribution="Photo by Test Author";
            }
            post.setImageOptions(options);post.setImageUrl(options.get(0).localUri);
            long id=helper.insertPost(post);assertTrue(id>0);
            post.setImageUrl(options.get(1).localUri);helper.updatePost(post);
            helper.close();helper=new DatabaseHelper(isolated);
            Post restored=helper.getPostById(id);
            assertEquals(3,restored.getImageOptions().size());assertEquals(2,restored.getImageVariantIndex());
            assertEquals(options.get(1).sourceUrl,restored.getSelectedWebImage().sourceUrl);
            assertEquals(options.get(1).localUri,restored.getImageUrl());
            assertEquals("Test Author",restored.getSelectedWebImage().creator);
            assertEquals("by",restored.getSelectedWebImage().license);
            assertEquals(options.get(1).licenseUrl,restored.getSelectedWebImage().licenseUrl);
            assertEquals("Photo by Test Author",restored.getSelectedWebImage().attribution);
        } finally {helper.close();app.deleteDatabase(unique);}
    }

    @Test public void upgradeFromEightKeepsExistingPost() {
        Context app=ApplicationProvider.getApplicationContext();
        DatabaseHelper helper=new DatabaseHelper(app);
        try(SQLiteDatabase db=SQLiteDatabase.create(null)) {
            helper.onCreate(db);
            db.execSQL("ALTER TABLE posts DROP COLUMN image_options");
            db.execSQL("ALTER TABLE posts DROP COLUMN image_search_page");
            db.execSQL("INSERT INTO posts (topic,image_url) VALUES ('old draft','file:///old.jpg')");
            helper.onUpgrade(db,8,9);
            try(android.database.Cursor row=db.rawQuery("SELECT topic,image_url,image_options,image_search_page FROM posts",null)) {
                assertTrue(row.moveToFirst());assertEquals("old draft",row.getString(0));
                assertEquals("file:///old.jpg",row.getString(1));assertTrue(row.isNull(2));assertEquals(0,row.getInt(3));
            }
        } finally {helper.close();}
    }

    @Test public void openingExistingV9RepairsMissingColumnsWithoutLosingDraft() throws Exception {
        Context app=ApplicationProvider.getApplicationContext();
        String unique="v9-repair-"+UUID.randomUUID()+".db";
        Context isolated=new ContextWrapper(app) {
            @Override public java.io.File getDatabasePath(String ignored){return app.getDatabasePath(unique);}
            @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory) {
                return app.openOrCreateDatabase(unique,mode,factory);
            }
            @Override public SQLiteDatabase openOrCreateDatabase(String name,int mode,SQLiteDatabase.CursorFactory factory,android.database.DatabaseErrorHandler error) {
                return app.openOrCreateDatabase(unique,mode,factory,error);
            }
        };
        DatabaseHelper helper=new DatabaseHelper(isolated);
        try {
            SQLiteDatabase db=helper.getWritableDatabase();
            db.execSQL("INSERT INTO posts (topic,image_url,status) VALUES ('legacy v9','file:///legacy.jpg','DRAFT')");
            long legacyId=android.database.DatabaseUtils.longForQuery(db,"SELECT id FROM posts WHERE topic = ?",new String[]{"legacy v9"});
            db.execSQL("ALTER TABLE posts DROP COLUMN image_options");
            db.execSQL("ALTER TABLE posts DROP COLUMN image_search_page");
            assertEquals(10,db.getVersion());
            // A legacy projection is also safe before onOpen has repaired the schema.
            try(android.database.Cursor cursor=db.rawQuery("SELECT * FROM posts WHERE id = ?",new String[]{String.valueOf(legacyId)})) {
                assertTrue(cursor.moveToFirst());
                java.lang.reflect.Method read=DatabaseHelper.class.getDeclaredMethod("cursorToPost",android.database.Cursor.class);
                read.setAccessible(true);Post legacy=(Post)read.invoke(helper,cursor);
                assertTrue(legacy.getImageOptions().isEmpty());assertEquals(0,legacy.getImageVariantIndex());
            }
            helper.close();helper=new DatabaseHelper(isolated);
            Post restored=helper.getPostById(legacyId);
            assertEquals("legacy v9",restored.getTopic());assertEquals("file:///legacy.jpg",restored.getImageUrl());
            assertTrue(restored.getImageOptions().isEmpty());assertEquals(0,restored.getImageVariantIndex());
            restored.setImageVariantIndex(2);helper.updatePost(restored);
            helper.close();helper=new DatabaseHelper(isolated);
            assertEquals(2,helper.getPostById(restored.getId()).getImageVariantIndex());
        } finally {helper.close();app.deleteDatabase(unique);}
    }
}
