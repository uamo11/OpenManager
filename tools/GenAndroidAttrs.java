import com.reandroid.apk.AndroidFrameworks;
import com.reandroid.arsc.model.ResourceEntry;
import java.util.*;
public class GenAndroidAttrs {
    public static void main(String[] a) throws Exception {
        TreeMap<Integer,String> m = new TreeMap<>();
        Iterator<ResourceEntry> it = AndroidFrameworks.getLatest().getTableBlock().getResources();
        while (it.hasNext()) { ResourceEntry e = it.next(); if ("attr".equals(e.getType())) m.put(e.getResourceId(), e.getName()); }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer,String> e : m.entrySet()) sb.append(String.format("%08x %s%n", e.getKey(), e.getValue()));
        System.out.print(sb);
    }
}
