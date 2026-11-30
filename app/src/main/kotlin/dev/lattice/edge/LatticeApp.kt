package dev.lattice.edge

import android.app.Application
import android.content.Context

class LatticeApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }
}

val Context.graph: AppGraph get() = (applicationContext as LatticeApp).graph
