package com.om.docs;
import java.io.File;
/** As the one of Termux: it says nothing about links, and refuses a folder with something inside. */
public class Q extends P { String kind() { return "plain"; } boolean extras() { return false; } boolean delete(File f) { return f.delete(); } }
