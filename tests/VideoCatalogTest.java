package com.dot.videopocket;

import java.util.*;

public class VideoCatalogTest {
    private static int count;
    private static void ok(boolean value) {
        if(!value)throw new AssertionError("Test "+(count+1)+" failed");
        count++;
    }
    public static void main(String[] args) {
        List<VideoCatalog.Category> categories=Arrays.asList(new VideoCatalog.Category("x","技术"),new VideoCatalog.Category("y","Travel"));
        ok(VideoCatalog.text("  技术  ",24).equals("技术"));
        ok(VideoCatalog.text("  ",24)==null);
        ok(VideoCatalog.text(null,24)==null);
        ok(VideoCatalog.text("movie\nname",24)==null);
        ok(VideoCatalog.text("movie\u2028name",24)==null);
        ok(VideoCatalog.text("movie\u202ename",24)==null);
        ok(VideoCatalog.text("movie",4)==null);
        ok(VideoCatalog.text("电影片名",4).equals("电影片名"));
        ok(VideoCatalog.categoryName("全部")==null);
        ok(VideoCatalog.categoryName("  未分类  ")==null);
        ok(VideoCatalog.categoryName("技术").equals("技术"));
        ok(VideoCatalog.duplicate(categories,"TRAVEL","x"));
        ok(!VideoCatalog.duplicate(categories,"TRAVEL","y"));
        ok(!VideoCatalog.duplicate(categories,"Talk",VideoCatalog.NONE));
        ok(VideoCatalog.includes(VideoCatalog.ALL,"y"));
        ok(VideoCatalog.includes(VideoCatalog.ALL,VideoCatalog.NONE));
        ok(VideoCatalog.includes(VideoCatalog.NONE,VideoCatalog.NONE));
        ok(!VideoCatalog.includes(VideoCatalog.NONE,"x"));
        ok(VideoCatalog.includes("x","x"));
        ok(!VideoCatalog.includes("x","y"));
        ok(VideoCatalog.categoryOrNone("x",categories).equals("x"));
        ok(VideoCatalog.categoryOrNone("missing",categories).equals(VideoCatalog.NONE));
        ok(VideoCatalog.categoryOrNone(null,categories).equals(VideoCatalog.NONE));
        System.out.println(count+" catalog checks passed");
    }
}
