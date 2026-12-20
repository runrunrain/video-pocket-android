package com.dot.videopocket;

import android.content.SharedPreferences;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public final class VideoCatalogPersistenceTest {
    private static int checks;
    private static void expect(boolean condition) {
        if (!condition) throw new AssertionError("Failed persistence check " + (checks + 1));
        checks++;
    }
    public static void main(String[] args) {
        Map<String,Object> data=new HashMap<>();
        // Simulate records already present before updating to v0.3.0.
        data.put("download:21","original.mp4");
        SharedPreferences prefs=(SharedPreferences)Proxy.newProxyInstance(
            VideoCatalogPersistenceTest.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},
            (receiver,method,a)->{
                switch(method.getName()){
                    case "getAll":return new HashMap<>(data);
                    case "getString":return data.getOrDefault((String)a[0],a[1]);
                    case "edit":return editor(data);
                    default:throw new UnsupportedOperationException(method.getName());
                }
            });
        VideoCatalog catalog=new VideoCatalog(prefs);
        expect(catalog.category("download:21",catalog.categories()).equals(VideoCatalog.NONE));
        String key=catalog.create("学习");
        expect(key!=null);
        catalog.move("download:21",key);
        catalog.setFilter(key);
        catalog.renameVideo("download:21","课程");
        catalog.addDownload("download:22","clip.mp4",key);
        expect(key.equals(catalog.category("download:21",catalog.categories())));
        expect(key.equals(catalog.category("download:22",catalog.categories())));
        expect("课程".equals(catalog.title("download:21","original.mp4")));
        expect(catalog.rename(key,"学习视频"));
        expect("学习视频".equals(catalog.categoryLabel(key,catalog.categories())));
        catalog.removeCategory(key);
        expect(VideoCatalog.ALL.equals(catalog.filter(catalog.categories())));
        expect(VideoCatalog.NONE.equals(catalog.category("download:21",catalog.categories())));
        expect(VideoCatalog.NONE.equals(catalog.category("download:22",catalog.categories())));
        expect(data.get("download:21").equals("original.mp4"));
        expect(data.get("download:22").equals("clip.mp4"));
        expect("课程".equals(catalog.title("download:21","original.mp4")));
        catalog.removeVideo("download:22");
        expect(!data.containsKey("download:22") && data.containsKey("download:21"));
        System.out.println(checks+" catalog persistence checks passed");
    }
    private static SharedPreferences.Editor editor(Map<String,Object> state){
        Map<String,Object> delta=new HashMap<>();
        return (SharedPreferences.Editor)Proxy.newProxyInstance(
            VideoCatalogPersistenceTest.class.getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},
            (receiver,method,a)->{
                switch(method.getName()){
                    case "putString":delta.put((String)a[0],a[1]);return receiver;
                    case "remove":delta.put((String)a[0],null);return receiver;
                    case "apply":
                        for(Map.Entry<String,Object> change:delta.entrySet()){
                            if(change.getValue()==null)state.remove(change.getKey());else state.put(change.getKey(),change.getValue());
                        }
                        return null;
                    default:throw new UnsupportedOperationException(method.getName());
                }
            });
    }
}
