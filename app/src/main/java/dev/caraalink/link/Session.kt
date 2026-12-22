package dev.caraalink.link
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.usb.UsbAccessoryConnection
import android.hardware.usb.UsbAccessory
import android.content.Context

interface CarTransport { fun stop(reason:String) }
interface MirrorStream {
    val localId:Int
    val closed:Boolean
    fun write(data:ByteArray)
    fun backlogAgeMs():Long
    fun clearBacklog()
}
class Queued(val bytes:ByteArray) {
    private val start = android.os.SystemClock.elapsedRealtime()
    fun ageMs() = android.os.SystemClock.elapsedRealtime()-start
}
class Session {
    private var transport:AdbTransport? = null
    fun start(context:Context, device:UsbAccessory, status:java.util.function.Consumer<String>) {
        val conn = UsbAccessoryConnection.open(context,device) ?: return status.accept("USB недоступен")
        val logger = DiagnosticLogger()
        val pxc = PxcChannel(logger, { status.accept("CarbitLink: получены параметры ГУ") })
        transport = AdbTransport(conn,logger,{ service ->
            if(service=="tcp:10922") pxc else null
        },{ status.accept(it) }).also { it.start() }
    }
    fun close() { transport?.stop("Activity closed") }
}