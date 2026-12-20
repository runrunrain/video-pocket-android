package com.dot.videopocket;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Recent unique page addresses, most recently visited first. The caller owns local persistence. */
final class BrowserHistory {
    static final int LIMIT=200;
    private static final int MAX_TITLE=160, MAX_ROW=34000;
    private final LinkedHashMap<String,Entry> entries=new LinkedHashMap<>();

    static final class Entry {
        final String url,title;
        final long time;
        Entry(String url,String title,long time){this.url=url;this.title=title;this.time=time;}
    }

    static String address(String raw,String scope){
        URI url=Policy.https(raw);
        return url!=null&&!Policy.isAd(url.getHost())&&Policy.within(url.getHost(),scope)?url.toString():null;
    }

    BrowserHistory(String encoded){
        if(encoded==null)return;
        for(String line:encoded.split("\n",LIMIT+1)){
            if(entries.size()==LIMIT)break;
            if(line.length()>MAX_ROW)continue;
            String[] fields=line.split("\t",-1);
            if(fields.length!=3)continue;
            try{
                long time=Long.parseLong(fields[0]);
                URI url=Policy.https(decode(fields[1]));
                if(time<=0||url==null||Policy.isAd(url.getHost()))continue;
                entries.putIfAbsent(url.toString(),new Entry(url.toString(),cleanTitle(decode(fields[2])),time));
            }catch(IllegalArgumentException ignored){ /* Keep other valid rows. */ }
        }
    }

    boolean record(String raw,String title,long time,String scope){
        String url=address(raw,scope);
        if(url==null||time<=0)return false;
        Entry old=entries.remove(url);
        String clean=cleanTitle(title);
        if(clean.isEmpty()&&old!=null)clean=old.title;
        entries.put(url,new Entry(url,clean,time));
        if(entries.size()>LIMIT){
            Iterator<String> oldest=entries.keySet().iterator();oldest.next();oldest.remove();
        }
        return true;
    }

    boolean remove(String url){return entries.remove(url)!=null;}
    void clear(){entries.clear();}
    List<Entry> recent(){
        List<Entry> result=new ArrayList<>(entries.values());Collections.reverse(result);return result;
    }

    String encode(){
        StringBuilder data=new StringBuilder();
        for(Entry entry:entries.values()){
            if(data.length()>0)data.append('\n');
            data.append(entry.time).append('\t').append(encode(entry.url)).append('\t').append(encode(entry.title));
        }
        return data.toString();
    }

    private static String cleanTitle(String title){
        if(title==null||title.isEmpty())return "";
        StringBuilder clean=new StringBuilder();
        for(int i=0;i<title.length()&&clean.length()<MAX_TITLE;){
            int c=title.codePointAt(i);i+=Character.charCount(c);
            if(Character.isWhitespace(c)||Character.isISOControl(c))clean.append(' ');
            else if(Character.getType(c)!=Character.FORMAT&&Character.getType(c)!=Character.SURROGATE
                &&clean.length()+Character.charCount(c)<=MAX_TITLE)clean.appendCodePoint(c);
        }
        return clean.toString().trim();
    }

    private static String encode(String value){
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
    private static String decode(String value){
        return new String(Base64.getDecoder().decode(value),StandardCharsets.UTF_8);
    }
}
