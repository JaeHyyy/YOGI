package com.example.front

import android.app.Activity
import android.content.Intent
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel

class MainActivity : FlutterActivity() {
    private var pendingArResult: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "yogi/wall_ar")
            .setMethodCallHandler { call, result ->
                if (call.method != "place" && call.method != "discover") {
                    result.notImplemented()
                    return@setMethodCallHandler
                }
                if (pendingArResult != null) {
                    result.error("busy", "AR 화면이 이미 열려 있어요", null)
                    return@setMethodCallHandler
                }

                val intent = Intent(this, WallArActivity::class.java)
                    .putExtra("placement", call.method == "place")
                    .putExtra("focused", call.argument<Boolean>("focused") == true)
                    .putExtra("mineOnly", call.argument<Boolean>("mineOnly") ?: false)
                    .putExtra("building", call.argument<Boolean>("building") == true)
                    .putExtra("size", call.argument<Int>("size") ?: 18)
                    .putExtra("font", call.argument<String>("font"))
                    .putExtra("fonts", ArrayList(call.argument<List<String>>("fonts").orEmpty()))
                    .putExtra("design", call.argument<String>("design"))
                    .putExtra("sizes", call.argument<List<Int>>("sizes").orEmpty().toIntArray())
                    .putExtra("designs", ArrayList(call.argument<List<String>>("designs").orEmpty()))
                    .putExtra("preview", call.argument<String>("preview"))
                    .putExtra("ids", ArrayList(call.argument<List<String>>("ids").orEmpty()))
                    .putExtra("texts", ArrayList(call.argument<List<String>>("texts").orEmpty()))
                    .putExtra("photos", ArrayList(call.argument<List<String>>("photos").orEmpty()))
                pendingArResult = result
                startActivityForResult(intent, WALL_AR_REQUEST)
            }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != WALL_AR_REQUEST) return
        val result = pendingArResult
        pendingArResult = null
        result?.success(if (resultCode == Activity.RESULT_OK) data?.getStringExtra("result") else null)
    }

    private companion object {
        const val WALL_AR_REQUEST = 490
    }
}
