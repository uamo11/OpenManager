package com.om.apkprobe;

public class DefaultGreeter implements Greeter {
    @Override
    public String greet() {
        return "services=ok";
    }
}
