package dev.caraalink.diagnostics
class DiagnosticLogger {
    fun log(message:String) { android.util.Log.i("CarLinkUSB",message.substringBefore(" hex=").substringBefore("{")) }
}