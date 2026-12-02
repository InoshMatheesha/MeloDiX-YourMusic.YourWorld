package io.github.inoshmatheesha.melodix

/** JNI side of node_bridge.cpp. */
object NodeBridge {
    init {
        System.loadLibrary("c++_shared")
        System.loadLibrary("node")
        System.loadLibrary("melodixnode")
    }

    @JvmStatic external fun setEnv(key: String, value: String)

    /** Runs Node with [args] (argv[0] first); blocks until Node exits. */
    @JvmStatic external fun startNode(args: Array<String>): Int
}
