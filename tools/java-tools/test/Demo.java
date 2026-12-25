import java.util.*;

public class Demo {
    static class Item { final String name; Item(String name) { this.name = name; } }

    interface Change { String of(String text); }

    static String greet(List<Item> items, Change change) {
        StringBuilder all = new StringBuilder();
        for (Item item : items) all.append(change.of(item.name)).append(' ');
        try { Integer.parseInt("x"); } catch (NumberFormatException e) { all.append("caught"); }
        return all.toString();
    }

    public static void main(String[] args) {
        System.out.println("OM-" + greet(Arrays.asList(new Item("jar"), new Item("dex")), text -> text.toUpperCase()));
    }
}
