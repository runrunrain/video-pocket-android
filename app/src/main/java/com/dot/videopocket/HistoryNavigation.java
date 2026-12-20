package com.dot.videopocket;

import java.net.URI;
import java.util.Objects;

/** Main-frame callback gate. Stale completions, blocked destinations and errors never add visits. */
final class HistoryNavigation {
    private String pending, finished;
    private boolean cancelled;

    void leaving(){pending=null;finished=null;cancelled=true;}
    void started(String url,String scope){
        pending=BrowserHistory.address(url,scope);finished=null;cancelled=pending==null;
    }
    void failed(String url){
        if(Objects.equals(url,pending))cancelled=true;
    }

    String finish(String url,String current,String scope){
        if(cancelled||pending==null||!pending.equals(url)||!pending.equals(current)
            ||BrowserHistory.address(url,scope)==null)return null;
        pending=null;finished=url;return url;
    }

    String updated(String url,String current,String scope,boolean reload){
        if(cancelled||pending!=null||finished==null||reload||!Objects.equals(url,current)
            ||finished.equals(url)||BrowserHistory.address(url,scope)==null)return null;
        URI from=Policy.https(finished),to=Policy.https(url);
        if(!from.getHost().equalsIgnoreCase(to.getHost()))return null;
        finished=url;return url;
    }

    void clear(){
        // Do not recreate a cleared entry when a page already loading finishes.
        if(pending!=null)leaving();
    }
}
