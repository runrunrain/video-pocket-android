package com.dot.videopocket;

import android.content.SharedPreferences;
import java.util.*;

/** Metadata only: every entry keeps its existing DownloadManager id or local filename. */
final class VideoCatalog {
    static final String ALL = "*";
    static final String NONE = "";
    static final String FILTER = "catalog:filter";
    private static final String CATEGORY = "catalog:category:";
    private static final String MEMBER = "catalog:member:";
    private static final String TITLE = "catalog:title:";
    private final SharedPreferences prefs;

    VideoCatalog(SharedPreferences prefs) { this.prefs=prefs; }

    static String text(String raw,int maxLength) {
        if(raw==null)return null;
        String normalized=raw.trim();
        if(normalized.isEmpty()||normalized.length()>maxLength)return null;
        for(int i=0;i<normalized.length();i++){
            char c=normalized.charAt(i);
            int type=Character.getType(c);
            if(Character.isISOControl(c)||type==Character.FORMAT||type==Character.LINE_SEPARATOR||type==Character.PARAGRAPH_SEPARATOR)return null;
        }
        return normalized;
    }

    static String categoryName(String raw) {
        String name=text(raw,24);
        if("全部".equals(name)||"未分类".equals(name))return null;
        return name;
    }

    static boolean duplicate(Collection<Category> list,String value,String except) {
        for(Category c:list)if(!c.id.equals(except)&&c.name.equalsIgnoreCase(value))return true;
        return false;
    }

    static boolean includes(String filter,String category) {
        return ALL.equals(filter)||Objects.equals(filter,category);
    }

    static String categoryOrNone(String id,Collection<Category> list) {
        for(Category c:list)if(c.id.equals(id))return id;
        return NONE;
    }

    static final class Category {
        final String id,name;
        Category(String id,String name){this.id=id;this.name=name;}
    }

    List<Category> categories() {
        List<Category> out=new ArrayList<>();
        for(Map.Entry<String,?> e:prefs.getAll().entrySet()){
            if(e.getKey().startsWith(CATEGORY)&&e.getValue() instanceof String){
                out.add(new Category(e.getKey().substring(CATEGORY.length()),(String)e.getValue()));
            }
        }
        out.sort(Comparator.comparing((Category c)->c.name,String.CASE_INSENSITIVE_ORDER).thenComparing(c->c.id));
        return out;
    }

    String create(String raw) {
        String name=categoryName(raw);
        if(name==null||duplicate(categories(),name,NONE))return null;
        String id=UUID.randomUUID().toString();
        prefs.edit().putString(CATEGORY+id,name).apply();
        return id;
    }

    boolean rename(String id,String raw) {
        String name=categoryName(raw);
        List<Category> cats=categories();
        if(name==null||categoryOrNone(id,cats).isEmpty()||duplicate(cats,name,id))return false;
        prefs.edit().putString(CATEGORY+id,name).apply();
        return true;
    }

    void removeCategory(String id) {
        if(id==null||id.isEmpty()||ALL.equals(id))return;
        SharedPreferences.Editor edit=prefs.edit().remove(CATEGORY+id);
        for(Map.Entry<String,?> e:prefs.getAll().entrySet()){
            if(e.getKey().startsWith(MEMBER)&&id.equals(e.getValue()))edit.remove(e.getKey());
        }
        if(id.equals(prefs.getString(FILTER,ALL)))edit.putString(FILTER,ALL);
        edit.apply();
    }

    String category(String key,List<Category> cats) {
        return categoryOrNone(prefs.getString(MEMBER+key,NONE),cats);
    }

    String categoryLabel(String id,List<Category> cats) {
        if(ALL.equals(id))return "全部";
        for(Category c:cats)if(c.id.equals(id))return c.name;
        return "未分类";
    }

    String filter(List<Category> cats) {
        String saved=prefs.getString(FILTER,ALL);
        return ALL.equals(saved)?ALL:categoryOrNone(saved,cats);
    }

    void setFilter(String id){prefs.edit().putString(FILTER,id).apply();}

    String title(String key,String fallback){return prefs.getString(TITLE+key,fallback);}

    boolean renameVideo(String key,String raw) {
        String title=text(raw,80);
        if(title==null)return false;
        prefs.edit().putString(TITLE+key,title).apply();
        return true;
    }

    void move(String key,String id) {
        SharedPreferences.Editor edit=prefs.edit();
        setCategory(edit,key,id);
        edit.apply();
    }

    private void setCategory(SharedPreferences.Editor edit,String key,String id) {
        if(NONE.equals(categoryOrNone(id,categories())))edit.remove(MEMBER+key);
        else edit.putString(MEMBER+key,id);
    }

    void addDownload(String key,String filename,String category) {
        SharedPreferences.Editor edit=prefs.edit().putString(key,filename);
        setCategory(edit,key,category);
        edit.apply();
    }

    void removeVideo(String key) {
        SharedPreferences.Editor edit=prefs.edit().remove(MEMBER+key).remove(TITLE+key);
        if(key.startsWith("download:"))edit.remove(key);
        edit.apply();
    }
}
