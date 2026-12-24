package dev.carlink.launcher

import androidx.car.app.*
import android.content.*
import android.graphics.*
import android.view.*
import android.widget.*

class MenuPhotoActivity: android.app.Activity(){
    override fun onCreate(state:android.os.Bundle?){
        super.onCreate(state)
        if(state==null) startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        },71)
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=71) return
        val uri=data?.data
        if(resultCode!=RESULT_OK || uri==null){ finish(); return }
        LauncherWorkers.submit {
            val ok=runCatching {
                val options=android.graphics.BitmapFactory.Options().apply{inJustDecodeBounds=true}
                contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)}
                require(options.outWidth>0 && options.outHeight>0)
                while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize.coerceAtLeast(1)>2048)
                    options.inSampleSize=options.inSampleSize.coerceAtLeast(1)*2
                options.inJustDecodeBounds=false
                val image=requireNotNull(contentResolver.openInputStream(uri)?.use{android.graphics.BitmapFactory.decodeStream(it,null,options)})
                val temporary=java.io.File.createTempFile("menu-",".tmp",filesDir)
                try {
                    temporary.outputStream().use{check(image.compress(android.graphics.Bitmap.CompressFormat.JPEG,92,it))}
                    MenuBackgroundStore.savePhoto(this,temporary)
                } finally {
                    temporary.delete()
                    image.recycle()
                }
            }.isSuccess
            runOnUiThread{
                Toast.makeText(this,if(ok)"Фон меню сохранён" else "Не удалось открыть фото",Toast.LENGTH_SHORT).show()
                finish()
            }
        } ?: run {
            Toast.makeText(this, "Не удалось сохранить фон: очередь занята. Повторите позже", Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
