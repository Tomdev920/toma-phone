package com.tamer.toma.access

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import com.tamer.toma.data.DirectActions
import com.tamer.toma.data.Planner
import com.tamer.toma.data.TomaLog

/**
 * وصفات الحركات المسمّاة: خطوات جاهزة من أول تشغيل، من غير ما المستخدم يعلّمنا حاجة.
 *
 * كل وصفة ليها: الخطوات (أو فعل مباشر في [DirectActions]) + التحقق بتاعها.
 * اللي مش مضمون على شاشة سامسونج مكتوب عليه [Recipe.needsCapture] — بيتسجّل من شاشته
 * مرة واحدة، مش بيتخمّن.
 */
object MoveRecipes {

    /** خطوة واحدة: نفس قاموس [MoveLoop] بالظبط. */
    data class Step(val move: String, val arg: String = "")

    data class Recipe(
        val id: String,
        val aliases: List<String>,
        val steps: List<Step> = emptyList(),
        /** فعل مباشر في DirectActions بدل الخطوات. */
        val direct: String = "",
        val directText: String = "",
        val directTarget: String = "",
        /** محتاجة تتسجّل من شاشته — مسار سامسونج مش مضمون. */
        val needsCapture: Boolean = false,
        val note: String = ""
    )

    val ALL: List<Recipe> = listOf(
        // ١) واي فاي: أندرويد ١٢ مابيسمحش لتطبيق يقفله/يشغله لوحده — بنفتح اللوحة
        //    وبنتحقق إن اللوحة/الإعدادات فتحت. التحويل الفعلي بيتسجّل من شاشته.
        Recipe(
            id = "wifi_on",
            aliases = listOf("wifi", "واي فاي", "شغل الواي فاي"),
            direct = "toggle",
            directText = "wifi on",
            directTarget = "wifi",
            needsCapture = true,
            note = "فتح لوحة الواي فاي؛ التحويل نفسه محتاج دوسة منه على أندرويد ١٢"
        ),
        Recipe(
            id = "wifi_off",
            aliases = listOf("اقفل الواي فاي", "wifi off"),
            direct = "toggle",
            directText = "wifi off",
            directTarget = "wifi",
            needsCapture = true,
            note = "نفس الحالة — أندرويد ١٢ بيمنع القفل البرمجي"
        ),

        // ٢) بلوتوث: DirectActions بيتحقق من الحالة الحقيقية
        Recipe(
            id = "bluetooth_on",
            aliases = listOf("bluetooth", "بلوتوث", "شغل البلوتوث"),
            direct = "toggle",
            directText = "bluetooth on",
            directTarget = "bluetooth"
        ),
        Recipe(
            id = "bluetooth_off",
            aliases = listOf("اقفل البلوتوث", "bluetooth off"),
            direct = "toggle",
            directText = "bluetooth off",
            directTarget = "bluetooth"
        ),

        // ٣) الصوت: AudioManager مباشرة + تحقق بالقراءة
        Recipe(id = "volume_up", aliases = listOf("صوت أعلى", "volume up")),
        Recipe(id = "volume_down", aliases = listOf("صوت أوطى", "volume down")),
        Recipe(id = "volume_mute", aliases = listOf("سايلنت", "mute", "كتم")),

        // ٤) السطوع: DirectActions بيكتب ويقرا القيمة من الجهاز
        Recipe(
            id = "brightness_up",
            aliases = listOf("سطوع أعلى", "brightness up"),
            direct = "toggle",
            directText = "brightness up",
            directTarget = "brightness"
        ),
        Recipe(
            id = "brightness_down",
            aliases = listOf("سطوع أوطى", "brightness down"),
            direct = "toggle",
            directText = "brightness down",
            directTarget = "brightness"
        ),

        // ٥) الكشاف: بيتأكد من الكاميرا إنه ولع فعلًا
        Recipe(
            id = "torch_on",
            aliases = listOf("شغل الكشاف", "torch on"),
            direct = "toggle",
            directText = "torch on",
            directTarget = "torch"
        ),
        Recipe(
            id = "torch_off",
            aliases = listOf("اقفل الكشاف", "torch off"),
            direct = "toggle",
            directText = "torch off",
            directTarget = "torch"
        ),

        // ٦) الداتا: مفيش API على أندرويد ١٢ — بنفتح شاشة الاستخدام
        Recipe(
            id = "mobile_data",
            aliases = listOf("الداتا", "موبايل داتا", "mobile data"),
            steps = listOf(Step("open_settings", "data")),
            needsCapture = true,
            note = "فتح شاشة استخدام البيانات؛ التحويل محتاج تسجيل من شاشته"
        ),

        // ٧) سكرين شوت: من الـAccessibility API وبنتحقق إن الصورة اتسجلت في المعرض
        Recipe(id = "screenshot", aliases = listOf("سكرين شوت", "screenshot", "صور الشاشة")),

        // ٨) الكاميرا: الفتح مضمون، الغالق محتاج شاشته
        Recipe(
            id = "camera_capture",
            aliases = listOf("صور", "التقط صورة", "camera"),
            steps = listOf(Step("open_app", "camera")),
            needsCapture = true,
            note = "فتح الكاميرا؛ زرار الغالق بيتسجّل من شاشته"
        ),

        // ٩) فتح تطبيق: الحركة البدائية موجودة أصلًا
        Recipe(id = "open_app", aliases = listOf("افتح تطبيق")),

        // ١٠) قفل تطبيق: من الشاشات الأخيرة — السحب بيتسجّل من شاشته
        Recipe(
            id = "close_app",
            aliases = listOf("اقفل التطبيق", "close app"),
            needsCapture = true,
            note = "قفل التطبيق من الشاشات الأخيرة محتاج تسجيل السحب من شاشته"
        )
    )

    private val BY_ID = ALL.associateBy { it.id }

    fun byId(id: String): Recipe? = BY_ID[id.trim().lowercase()]

    /** الأسماء اللي الموديل يقدر يستخدمها في أداة move. */
    val IDS: List<String> = ALL.map { it.id }

    data class Outcome(val ok: Boolean, val text: String)

    /**
     * تنفيذ وصفة. الخطوات بتمر على [MoveLoop] واحدة واحدة (وكل خطوة بتتحقق لوحدها)،
     * والأفعال المباشرة بتروح لـ[DirectActions] اللي بيتحقق من حالة النظام.
     */
    suspend fun run(ctx: Context, recipe: Recipe, arg: String = ""): Outcome {
        if (recipe.needsCapture && recipe.steps.isEmpty() && recipe.direct.isBlank()) {
            TomaLog.line("MOVE", "recipe-capture", "${recipe.id} | ${recipe.note}")
            return Outcome(false, "«${recipe.aliases.firstOrNull() ?: recipe.id}» محتاجة تتسجّل من شاشتك الأول")
        }
        if (recipe.id == "open_app") {
            return MoveLoop.runPrimitive(ctx, "open_app", arg).let { Outcome(it.ok, it.text) }
        }
        when (recipe.id) {
            "volume_up" -> return volume(ctx, AudioManager.ADJUST_RAISE)
            "volume_down" -> return volume(ctx, AudioManager.ADJUST_LOWER)
            "volume_mute" -> return mute(ctx)
            "screenshot" -> return screenshot(ctx)
        }
        if (recipe.direct.isNotBlank()) {
            val plan = Planner.Plan(
                action = recipe.direct,
                index = -1,
                pkg = "",
                direction = "",
                say = "",
                text = recipe.directText,
                target = recipe.directTarget
            )
            val res = DirectActions.run(ctx, plan)
            TomaLog.line("MOVE", "recipe", "${recipe.id} | direct=${recipe.direct} | ok=${res.ok} | ${res.say.take(50)}")
            return Outcome(res.ok, res.say)
        }
        for (step in recipe.steps) {
            val r = MoveLoop.runPrimitive(ctx, step.move, step.arg)
            if (!r.ok) {
                TomaLog.line("MOVE", "recipe-fail", "${recipe.id} | step=${step.move} ${step.arg} | ${r.text.take(50)}")
                return Outcome(false, r.text)
            }
        }
        TomaLog.line("MOVE", "recipe", "${recipe.id} | steps=${recipe.steps.size} | ok=true")
        return Outcome(true, "تم: ${recipe.aliases.firstOrNull() ?: recipe.id}")
    }

    // ---------- الصوت ----------

    private fun volume(ctx: Context, direction: Int): Outcome {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return Outcome(false, "مفيش تحكم في الصوت على الجهاز")
        val before = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        Thread.sleep(200)
        val after = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        TomaLog.line("MOVE", "recipe", "volume | before=$before | after=$after | max=$max")
        return if (after != before) Outcome(true, "الصوت بقى $after من $max")
        else Outcome(false, "الصوت ما اتغيّرش ($before من $max)")
    }

    private fun mute(ctx: Context): Outcome {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return Outcome(false, "مفيش تحكم في الصوت على الجهاز")
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        Thread.sleep(200)
        val after = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        TomaLog.line("MOVE", "recipe", "mute | after=$after")
        return if (after == 0) Outcome(true, "كتمت الصوت — والجهاز أكّده")
        else Outcome(false, "حاولت أكتم والصوت لسه $after")
    }

    // ---------- سكرين شوت ----------

    private fun screenshot(ctx: Context): Outcome {
        val svc = TomaAccessibilityService.instance
            ?: return Outcome(false, "خدمة الوصول مش شغالة — مفيش سكرين شوت من غيرها")
        val bmp = svc.takeScreenBitmap() ?: return Outcome(false, "مقدرتش أصوّر الشاشة")
        val name = "toma-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Screenshots")
            }
        }
        val uri = runCatching {
            ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull()
        if (uri == null) {
            bmp.recycle()
            return Outcome(false, "مقدرتش أفتح مكان الصورة في المعرض")
        }
        val saved = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            } ?: false
        }.getOrDefault(false)
        bmp.recycle()
        TomaLog.line("MOVE", "recipe", "screenshot | saved=$saved | uri=$uri")
        return if (saved) Outcome(true, "الصورة اتحفظت في المعرض")
        else Outcome(false, "الصورة اتفتح مكانها بس ما اتحفظتش")
    }
}
