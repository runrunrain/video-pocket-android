package com.dot.videopocket;

import java.util.Objects;

public final class BrowserHistoryTest {
    private static int count;
    private static final String A="https://example.org/a?p=%2F#页", B="https://example.net/b";
    public static void main(String[] args){
        BrowserHistory initial=new BrowserHistory(null);
        eq(0,initial.recent().size());
        eq(true,initial.record(A," 示例\t标题 🔖 ",100,"example.org"));
        eq(true,initial.record(B,"测试",200,"example.net"));
        eq(B,initial.recent().get(0).url);
        eq(true,initial.record(A,null,300,"example.org"));
        eq(2,initial.recent().size());
        eq(A,initial.recent().get(0).url);
        BrowserHistory restored=new BrowserHistory("bad-row\n"+initial.encode());
        eq(A,restored.recent().get(0).url);
        eq("示例 标题 🔖",restored.recent().get(0).title);
        eq(300L,restored.recent().get(0).time);
        eq(B,restored.recent().get(1).url);
        eq(false,restored.record("https://badexample.org/",null,400,"example.org"));
        eq(false,restored.record("https://user@example.org/",null,400,"example.org"));
        eq(false,restored.record("http://example.org/",null,400,"example.org"));
        eq(false,restored.record("https://ads.doubleclick.net/",null,400,"doubleclick.net"));
        eq(false,restored.remove("missing"));
        eq(true,restored.remove(A));
        eq(B,new BrowserHistory(restored.encode()).recent().get(0).url);
        restored.clear();
        eq(0,new BrowserHistory(restored.encode()).recent().size());

        for(int i=0;i<BrowserHistory.LIMIT+4;i++)initial.record("https://example.org/"+i,"页",1000+i,"example.org");
        eq(BrowserHistory.LIMIT,initial.recent().size());
        eq("https://example.org/4",initial.recent().get(BrowserHistory.LIMIT-1).url);
        eq(BrowserHistory.LIMIT,new BrowserHistory(initial.encode()).recent().size());
        String longUrl="https://example.org/" + String.join("",java.util.Collections.nCopies(8000,"页"));
        BrowserHistory unicode=new BrowserHistory(null);
        eq(true,unicode.record(longUrl,"\u202E标题",100,"example.org"));
        eq(longUrl,new BrowserHistory(unicode.encode()).recent().get(0).url);
        eq("标题",unicode.recent().get(0).title);

        HistoryNavigation gate=new HistoryNavigation();
        String scope="example.org", first="https://example.org/redirect", route="https://example.org/path";
        eq(null,gate.finish(A,A,scope));
        gate.started(first,scope);
        eq(null,gate.updated(first,first,scope,false));
        gate.started(A,scope);
        eq(null,gate.finish(first,A,scope));
        eq(null,gate.finish(A,first,scope));
        eq(A,gate.finish(A,A,scope));
        eq(null,gate.finish(A,A,scope));
        eq(null,gate.updated(B,B,scope,false));
        eq(null,gate.updated(route,route,scope,true));
        eq(route,gate.updated(route,route,scope,false));
        eq(null,gate.updated(route,route,scope,false));
        gate.started(A,scope);
        gate.failed(A);
        eq(null,gate.finish(A,A,scope));
        gate.started(A,scope);
        gate.clear();
        eq(null,gate.finish(A,A,scope));
        gate.started(A,scope);
        gate.leaving();
        eq(null,gate.finish(A,A,scope));
        gate.started(B,scope);
        eq(null,gate.finish(B,B,scope));
        gate.started(B,"example.net");
        eq(B,gate.finish(B,B,"example.net"));
        System.out.println(count+" browser history checks passed");
    }
    private static void eq(Object want,Object got){
        count++;
        if(!Objects.equals(want,got))throw new AssertionError("check "+count+": expected="+want+", got="+got);
    }
}
