package org.sample;

public class FluentMain {
    public static void main(String[] args) {
        FluentTest test = new FluentTest();
        test.name("hello");
        String n = test.name();
        test.id(42);
        int i = test.id();
    }
}
