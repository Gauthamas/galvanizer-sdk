package com.example.notes

// Not called by the sample: attach runs the same check and logs it (see the quick start, step 4).
// quickstart:begin
import android.util.Log
import `in`.gauthama.galvanizer.core.Galvanizer
import `in`.gauthama.galvanizer.core.Registry
fun logFindings(registry: Registry) =
    Galvanizer.checkAll(registry, mainThreadHandlers = true)
        .forEach { Log.w("Galvanizer", "${it.severity} ${it.action}: ${it.message}") }
// quickstart:end
