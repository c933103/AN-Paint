/* AN Paint, 2026-09-12. GNU AGPL-3.0-or-later. */
package paint.anpaint.android

import android.app.Activity
import android.app.Dialog
import android.app.Instrumentation
import android.app.LocaleConfig
import android.app.LocaleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Build
import android.os.Looper
import android.os.LocaleList
import android.os.SystemClock
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import org.catrobat.paintroid.R
import org.catrobat.paintroid.classic.AssemblyActivity
import org.catrobat.paintroid.classic.AssemblyImage
import org.catrobat.paintroid.classic.AssemblyRenderer
import org.catrobat.paintroid.classic.Attachment
import org.catrobat.paintroid.classic.ImageAssembly
import org.catrobat.paintroid.classic.ImagePosition
import org.catrobat.paintroid.classic.SnapEdge
import org.catrobat.paintroid.classic.ClassicPaintActivity
import org.catrobat.paintroid.classic.ImageFormat
import org.catrobat.paintroid.classic.ImageDimensions
import org.catrobat.paintroid.classic.ImageMemoryPolicy
import org.catrobat.paintroid.classic.ImageResizeDialog
import org.catrobat.paintroid.classic.ImportMemoryRequirements
import org.catrobat.paintroid.classic.ImportPlan
import org.catrobat.paintroid.classic.HeifCodec
import org.catrobat.paintroid.classic.JxlCodec
import org.catrobat.paintroid.classic.LegalInfo
import org.catrobat.paintroid.classic.MediaGalleryActivity
import org.catrobat.paintroid.classic.ToolCategory
import org.catrobat.paintroid.classic.ToolCategoryButton
import org.catrobat.paintroid.classic.PaintTool
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Runs the installed application, real tab panels, bitmap renderer and FileProvider.
 * Only the external picker/recipient/gallery activity is substituted by an Android
 * ActivityMonitor; no drawing, decoding, encoding or app activity is simulated.
 * These emulator tests complement, and do not claim, physical ARM-device testing.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion=26)
class EditorDeviceTest {
    private val instrumentation=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private val device get()=UiDevice.getInstance(instrumentation)
    private lateinit var scenario: ActivityScenario<ClassicPaintActivity>
    private lateinit var activity: ClassicPaintActivity
    private lateinit var monitor: ExternalActivities
    private var originalLanguageTag=""
    private val lifecycleCallback=ActivityLifecycleCallback { observed,stage ->
        // Android's app-locale change can recreate the Activity even when its
        // ordinary configuration callback is handled. Never keep a dead editor.
        if(observed is ClassicPaintActivity && stage==Stage.CREATED) activity=observed
    }
    private val fixtures=mutableListOf<File>()

    private class ExternalActivities : Instrumentation.ActivityMonitor() {
        val requests=CopyOnWriteArrayList<Intent>()
        val nextResult=AtomicReference<Intent?>()
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            val isPicker=intent.action==Intent.ACTION_OPEN_DOCUMENT || intent.action==Intent.ACTION_GET_CONTENT || intent.action==Intent.ACTION_CREATE_DOCUMENT
            val isGallery=intent.component?.className==MediaGalleryActivity::class.java.name
            if(!isPicker && intent.action!=Intent.ACTION_CHOOSER && !isGallery) return null
            requests.add(Intent(intent))
            val result=if(isPicker || isGallery) nextResult.getAndSet(null) else null
            if(isGallery && result!=null) intent.getStringExtra("image_credit_session")?.let {result.putExtra("image_credit_session",it)}
            return Instrumentation.ActivityResult(if(result==null) Activity.RESULT_CANCELED else Activity.RESULT_OK,result)
        }
    }

    @Before fun launchInstalledApp() {
        assertEquals("paint.anpaint.android",context.packageName)
        originalLanguageTag=if(Build.VERSION.SDK_INT>=33)
            context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else context.getSharedPreferences("app-language",0).getString("language-tag","").orEmpty()
        instrumentation.runOnMainSync {ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(lifecycleCallback)}
        context.filesDir.listFiles()?.filter {it.name.startsWith("classic-")}?.forEach {it.delete()}
        listOf("classic-ui","recent-colours","export").forEach {context.getSharedPreferences(it,0).edit().clear().commit()}
        monitor=ExternalActivities();instrumentation.addMonitor(monitor)
        val launch=context.packageManager.getLaunchIntentForPackage(context.packageName)
        assertNotNull("Installed AN Paint must have a launcher entry",launch)
        assertEquals(ClassicPaintActivity::class.java.name,launch!!.component!!.className)
        scenario=ActivityScenario.launch(launch)
        scenario.onActivity {activity=it}
        awaitState("initial canvas layout") {it.startupReady && it.paintCanvas.width>0 && it.paintCanvas.height>0 && !it.busy}
        onMain {it.document.newImage(100,100);it.document.markSaved();it.paintCanvas.fit()}
        dismissClipboardOverlay()
    }

    @After fun closeInstalledApp() {
        try {
            if(::scenario.isInitialized) {
                // Let onStop's real draft write finish before destroying the activity,
                // so a previous test cannot overwrite the next test's fresh fixture.
                scenario.moveToState(Lifecycle.State.CREATED)
                awaitState("pending save before close") {!it.busy}
                // AndroidX 1.6.1 close() starts its EmptyActivity again even when
                // moveToState(CREATED) already left that helper resumed. No second
                // onResume arrives, so its helper waits the full 45-second timeout.
                // Finish the stopped activity normally, preserving the completed
                // onStop autosave without triggering another stop/save cycle.
                onMain {it.finish()}
                awaitState("activity destroyed after autosave") {it.isDestroyed}
                scenario.close()
            }
        } finally {
            // A failed assertion/teardown must not leave a monitor intercepting the
            // next test's picker results or leak a vertical locale into its layout.
            if(::monitor.isInitialized) instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync {ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycleCallback)}
            restoreOriginalLanguage()
            fixtures.forEach {it.delete()}
            if(::activity.isInitialized) dismissClipboardOverlay()
        }
    }


    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun stoppedEditorReceivesExternalCantoneseLocaleOnResume() {
        chooseAppLanguage("en-001")
        awaitState("English baseline") {
            it.startupReady && !it.busy &&
                it.resources.configuration.locales[0].toLanguageTag()=="en-001"
        }
        val events=CopyOnWriteArrayList<String>()
        val observer=ActivityLifecycleCallback { observed,stage ->
            if(observed is ClassicPaintActivity) events.add(
                "${SystemClock.uptimeMillis()}:${System.identityHashCode(observed)}:$stage")
        }
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(observer)
        }
        try {
            val apk=File(context.applicationInfo.sourceDir)
            val digest=java.security.MessageDigest.getInstance("SHA-256")
            apk.inputStream().use { input ->
                val buffer=ByteArray(65536)
                while(true) {
                    val count=input.read(buffer)
                    if(count<0) break
                    digest.update(buffer,0,count)
                }
            }
            val apkSha=digest.digest().joinToString("") {"%02x".format(it.toInt() and 255)}
            val version=context.packageManager.getPackageInfo(context.packageName,0)
            android.util.Log.i("StoppedCantoneseTest",org.json.JSONObject()
                .put("phase","before_stop").put("package",context.packageName)
                .put("apk_sha256",apkSha).put("version_name",version.versionName)
                .put("version_code",version.longVersionCode).put("api",Build.VERSION.SDK_INT)
                .put("build_fingerprint",Build.FINGERPRINT).toString())
            scenario.moveToState(Lifecycle.State.CREATED)
            awaitState("stopped editor autosave complete") {!it.busy}
            instrumentation.runOnMainSync {
                assertEquals("Real editor stopped before external change",Stage.STOPPED,
                    ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(activity))
            }
            assertTrue("Stop callback observed",events.any {it.endsWith(":STOPPED")})
            // System service command, not AppLanguage.select/refresh or the picker callback.
            // This tests platform delivery, not the Settings app's UI.
            val response=device.executeShellCommand(
                "cmd locale set-app-locales paint.anpaint.android --user current --locales yue-Hant")
            // UiDevice executes one command, not shell syntax. The service postcondition
            // below, rather than empty stdout or an unexecuted echo, proves acceptance.
            android.util.Log.i("StoppedCantoneseTest","external_command_output=$response")
            assertEquals("Platform accepted exact Cantonese tag","yue-Hant",
                context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            scenario.moveToState(Lifecycle.State.RESUMED)
            awaitState("resumed Cantonese resources") {
                it.startupReady && !it.busy &&
                    it.resources.configuration.locales[0].toLanguageTag()=="yue-Hant"
            }
            click("menu_File")
            onMain { editor ->
                assertEquals(Stage.RESUMED,
                    ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(editor))
                // Canonical wording is selected independently of the editor's Resources.
                // Keep the Cantonese routing boundary without freezing approved prose.
                fun selectedResources(tag: String)=context.createConfigurationContext(
                    android.content.res.Configuration().apply {
                        setLocales(LocaleList.forLanguageTags(tag))
                    }).resources
                val cantonese=selectedResources("yue-Hant")
                val english=selectedResources("en-001")
                val labels=linkedMapOf("menu_File" to R.string.ui_menu_file,"command_File_2" to R.string.ui_save)
                val mounted=org.json.JSONObject()
                for((tag,id) in labels) {
                    val expected=cantonese.getString(id)
                    assertNotEquals("Cantonese catalogue differs from English for $tag",
                        english.getString(id),expected)
                    val view=editor.window.decorView.findViewWithTag<TextView>(tag)
                        ?: throw AssertionError("Missing mounted $tag")
                    assertEquals("Mounted $tag after external locale change",expected,view.text.toString())
                    assertTrue("Mounted $tag visible",view.isShown &&
                        view.getGlobalVisibleRect(Rect()))
                    mounted.put(tag,view.text.toString())
                }
                android.util.Log.i("StoppedCantoneseTest",org.json.JSONObject()
                    .put("package",context.packageName).put("apk_sha256",apkSha)
                    .put("version_name",version.versionName).put("version_code",version.longVersionCode)
                    .put("api",Build.VERSION.SDK_INT).put("build_fingerprint",Build.FINGERPRINT)
                    .put("platform_tag",context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
                    .put("activity_tag",editor.resources.configuration.locales[0].toLanguageTag())
                    .put("lifecycle",org.json.JSONArray(events))
                    .put("mounted_labels",mounted).toString())
            }
        } finally {
            instrumentation.runOnMainSync {
                ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(observer)
            }
        }
    }

    @Test fun filePickerLoadsOpaqueImageAndInsertionKeepsTheCurrentCanvas() {
        val file=fixture("device-open.png")
        val image=Bitmap.createBitmap(17,11,Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT);setPixel(2,3,Color.RED)
        }
        try {file.outputStream().use {assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}} finally {image.recycle()}
        onMain {it.document.background=Color.YELLOW}
        monitor.nextResult.set(resultFor(file))
        menu("File",text(R.string.ui_load_image))
        awaitState("picker result decoded") {!it.busy && it.document.bitmap.width==17 && it.document.bitmap.height==11}
        val open=monitor.requests.single {it.action==Intent.ACTION_OPEN_DOCUMENT}
        assertTrue(open.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*",open.type)
        onMain {
            assertEquals(Color.YELLOW,it.document.bitmap.getPixel(0,0))
            assertEquals(Color.RED,it.document.bitmap.getPixel(2,3))
            assertEquals(255,Color.alpha(it.document.bitmap.getPixel(0,0)))
            assertNull(it.lastIoError)
        }
        val permissions=context.packageManager.getPackageInfo(context.packageName,PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertFalse(permissions.contains("android.permission.READ_EXTERNAL_STORAGE"))

        monitor.nextResult.set(resultFor(file))
        otherImage(text(R.string.ui_from_device34))
        awaitState("image inserted as a floating selection") {!it.busy && it.document.selection?.floating==true}
        onMain {
            assertEquals(17,it.document.bitmap.width);assertEquals(11,it.document.bitmap.height)
            assertEquals(17,it.document.selection!!.image.width)
            assertEquals(PaintTool.SELECT,it.paintCanvas.tool)
            assertNull(it.lastIoError)
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun nomMinimumImportWarningUsesSelectedResourceInNativeDialog() {
        chooseAppLanguage("vi-Hani")
        awaitState("Chữ Nôm editor is ready") {
            it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                it.resources.configuration.locales[0].toLanguageTag()=="vi-Hani"
        }
        val mib=1024L*1024
        val budget=8*mib
        val resident=2*mib
        val requirements=ImportMemoryRequirements(2*mib)
        val dimensions=ImageDimensions(1600,1200)
        val minimum=ImportPlan.create(dimensions,ImageDimensions(1,1))
        val policy=ImageMemoryPolicy.calculate(512*mib,0,(budget+32*mib)*3,0,true)
        assertEquals(budget,policy.workingBytes)
        assertTrue(requirements.hasNativeWork)
        assertTrue("Resident editing work puts even the minimum above the budget",
            requirements.estimatedBytes(minimum,resident)>budget)
        assertFalse(requirements.accepts(policy,minimum,resident))

        var shown: android.app.AlertDialog?=null
        lateinit var dialog: android.app.AlertDialog
        lateinit var expected: String
        var resized=false
        var cancelled=0
        try {
            onMain { owner ->
                expected=owner.getString(R.string.ui_no_resize_fits_decoder_memory)
                // Deterministic admission pressure, with the installed production view.
                // No decoding, enormous allocation, or document change is needed.
                dialog=ImageResizeDialog(owner,dimensions,resident,{policy},
                    resize={resized=true},cancel={cancelled++},memoryRequirements=requirements).show()
                shown=dialog
            }
            awaitState("native localized minimum-size warning laid out") {
                val message=dialog.window?.decorView?.findViewWithTag<TextView>("resize_estimate")
                dialog.isShowing && dialog.window?.decorView?.hasWindowFocus()==true &&
                    message?.layout!=null && message.text.toString().endsWith("\n"+expected)
            }
            val cancelBounds=Rect()
            onMain { owner ->
                val message=requireNotNull(dialog.window!!.decorView.findViewWithTag<TextView>("resize_estimate"))
                message.requestRectangleOnScreen(Rect(0,0,message.width,message.height),true)
                val layout=requireNotNull(message.layout)
                assertEquals(message.text.length,layout.getLineEnd(layout.lineCount-1))
                assertTrue((0 until layout.lineCount).all {layout.getEllipsisCount(it)==0})
                val hanCodePoints=expected.codePoints().distinct().toArray().filter {
                    Character.UnicodeScript.of(it)==Character.UnicodeScript.HAN
                }
                assertTrue("Selected Chữ Nôm warning must contain Han characters",hanCodePoints.isNotEmpty())
                for(codePoint in hanCodePoints) {
                    assertTrue("Native warning font covers U+${codePoint.toString(16)}",
                        message.paint.hasGlyph(String(Character.toChars(codePoint))))
                }
                val messageBounds=Rect()
                assertTrue("The warning can be scrolled into view",message.getGlobalVisibleRect(messageBounds))
                val resize=requireNotNull(dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE))
                assertFalse("Do not let the impossible resize proceed",resize.isEnabled)
                val cancel=requireNotNull(dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE))
                assertEquals(owner.getString(R.string.ui_cancel),cancel.text.toString())
                assertTrue(cancel.isEnabled && cancel.getGlobalVisibleRect(cancelBounds))
                offsetToScreen(cancel,cancelBounds)
            }
            assertTrue(device.click(cancelBounds.centerX(),cancelBounds.centerY()))
            awaitState("native Cancel dismisses the warning") { !dialog.isShowing && cancelled==1 }
            onMain {assertFalse(resized)}
        } finally {
            onMain { shown?.takeIf { it.isShowing }?.dismiss() }
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun hakkaTaggedDibWarningKeepsTheEditingCanvasAndAllowsOpeningSrgbPng() {
        // Same embedded-profile V5 DIB structure as the shared-import host test.
        val dib=fixture("tagged-colour.dib").apply {
            writeBytes(java.nio.ByteBuffer.allocate(132).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0,124); putInt(4,1); putInt(8,1)
                putShort(12,1); putShort(14,24); putInt(56,0x4d424544)
            }.array())
        }
        fun png(name: String,width: Int,marker: Int)=fixture(name).also { file ->
            val image=Bitmap.createBitmap(width,20,Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE);setPixel(2,3,marker)
            }
            try {file.outputStream().use {assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}}
            finally {image.recycle()}
        }
        val first=png("hakka-seed.png",24,Color.MAGENTA)
        val repaired=png("hakka-replacement-srgb.png",28,Color.CYAN)
        val tags=listOf("hak-Hant-TW","hak-Latn-TW")
        val localized=(tags+listOf("en-GB")).associateWith {tag->
            context.createConfigurationContext(android.content.res.Configuration().apply {
                setLocales(LocaleList.forLanguageTags(tag))
            })
        }
        val samples=localized.values.map {it.getString(R.string.save20_unsupported_image_colour)}
        assertEquals("Both Hakka resources differ from one another and English",3,samples.toSet().size)
        fun focusedMessage()=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {root->
            root.findViewById<TextView>(android.R.id.message)?.takeIf {it.isShown && it.hasWindowFocus() && it.layout!=null}
        }
        fun tapButton(root: View, id: Int, expected: String) {
            val button=requireNotNull(root.findViewById<android.widget.Button>(id))
            assertEquals(expected,button.text.toString())
            assertTrue(button.hasWindowFocus() && button.isShown && button.isEnabled)
        }
        fun open(file: File, discard: Boolean, resource: android.content.Context) {
            awaitState("ready to open ${file.name}") {!it.busy && it.window.decorView.hasWindowFocus()}
            val before=monitor.requests.count {it.action==Intent.ACTION_OPEN_DOCUMENT}
            monitor.nextResult.set(resultFor(file))
            menu("File",activityText(R.string.ui_load_image))
            if(discard) {
                awaitState("unsaved document confirmation for ${file.name}") {focusedMessage()!=null}
                val rect=Rect()
                onMain {
                    val root=requireNotNull(focusedMessage()).rootView
                    tapButton(root,android.R.id.button3,resource.getString(R.string.ui_discard_changes23))
                    val button=root.findViewById<View>(android.R.id.button3)
                    assertTrue(button.getGlobalVisibleRect(rect));offsetToScreen(button,rect)
                }
                assertTrue(device.click(rect.centerX(),rect.centerY()))
            }
            awaitState("picker consumed ${file.name}") {
                monitor.nextResult.get()==null &&
                    monitor.requests.count {it.action==Intent.ACTION_OPEN_DOCUMENT}==before+1
            }
        }
        fun assertOpened(width: Int,marker: Int) {
            awaitState("replacement PNG opened") {
                !it.busy && it.lastIoError==null && !it.document.dirty &&
                    it.document.bitmap.width==width && it.document.bitmap.height==20 &&
                    it.document.bitmap.getPixel(2,3)==marker
            }
        }
        fun pixels(bitmap: Bitmap)=IntArray(bitmap.width*bitmap.height).also {
            bitmap.getPixels(it,0,bitmap.width,0,0,bitmap.width,bitmap.height)
        }
        for(tag in tags) {
            val language=requireNotNull(localized[tag])
            chooseAppLanguage(tag)
            awaitState("editor uses $tag") {
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            open(first,false,language);assertOpened(24,Color.MAGENTA)
            click("menu_Draw")
            click("tool_PENCIL")
            drag(8f,10f,18f,10f)
            lateinit var beforePixels: IntArray
            onMain {assertTrue(it.document.dirty);beforePixels=pixels(it.document.bitmap)}
            open(dib,true,language)
            val guidance=language.getString(R.string.save20_unsupported_image_colour)
            assertTrue("Conversion action is still present for $tag",guidance.contains("sRGB PNG"))
            val expected=language.getString(R.string.ui_could_not_open_image)+". "+guidance
            awaitState("displayed tagged DIB warning in $tag") {focusedMessage()?.text?.toString()==expected}
            val dismiss=Rect()
            onMain {
                val message=requireNotNull(focusedMessage())
                val layout=requireNotNull(message.layout)
                assertEquals(expected.length,layout.getLineEnd(layout.lineCount-1))
                assertTrue((0 until layout.lineCount).all {layout.getEllipsisCount(it)==0})
                tapButton(message.rootView,android.R.id.button1,language.getString(R.string.ui_ok))
                val button=message.rootView.findViewById<View>(android.R.id.button1)
                assertTrue(button.getGlobalVisibleRect(dismiss));offsetToScreen(button,dismiss)
            }
            assertTrue(device.click(dismiss.centerX(),dismiss.centerY()))
            awaitState("canvas editable after warning") {focusedMessage()==null && !it.busy && it.window.decorView.hasWindowFocus()}
            onMain {
                val bitmap=it.document.bitmap
                assertEquals(24,bitmap.width);assertEquals(20,bitmap.height)
                assertTrue("No unsaved edit was discarded on a rejected import",it.document.dirty)
                assertArrayEquals(beforePixels,pixels(bitmap))
            }
            open(repaired,true,language);assertOpened(28,Color.CYAN)
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechCanvasSelectionMovesResizesAndRotatesAndUndoRedoRestoreTheRenderedPixels() {
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        val cs=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        }).resources
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        }).resources

        fun controlCaption(tag: String,id: Int) {
            val expected=cs.getString(id)
            assertNotEquals("The control must not fall back to English: $tag",en.getString(id),expected)
            onMain {
                val control=it.window.decorView.findViewWithTag<View>(tag)
                assertTrue("Mounted editing control: $tag",control.isShown)
                assertEquals(expected,control.contentDescription.toString())
            }
        }
        // Use a small, predictable empty document. All marks and transforms below
        // are driven through the installed editor, not document state setters.
        onMain {
            it.document.newImage(240,240)
            it.document.foreground=Color.RED
            it.paintCanvas.pencilSize=10f
        }
        click("tool_PENCIL")
        onMain {it.paintCanvas.fit()}
        drag(51.5f,68.5f,81.5f,68.5f)
        onMain {assertEquals(Color.RED,it.document.bitmap.getPixel(65,68))}

        click("tool_SELECT")
        controlCaption("tool_SELECT",R.string.ui_rectangle_select)
        onMain {it.paintCanvas.fit()}
        drag(30.5f,49.5f,100.5f,89.5f)
        var left=0f
        var top=0f
        var width=0f
        onMain {
            val s=checkNotNull(it.document.selection)
            assertFalse("Selecting must not cut pixels yet",s.floating)
            assertEquals(Color.RED,it.document.bitmap.getPixel(65,68))
            left=s.rect.left;top=s.rect.top;width=s.rect.width()
        }
        drag(65.5f,69.5f,148.5f,143.5f)
        var right=0f
        var bottom=0f
        onMain {
            val s=checkNotNull(it.document.selection)
            assertTrue("Moving must lift the selected pixels",s.floating)
            assertEquals(left+83f,s.rect.left,0.1f)
            assertEquals(top+74f,s.rect.top,0.1f)
            assertEquals(Color.WHITE,it.document.bitmap.getPixel(65,68))
            right=s.rect.right;bottom=s.rect.bottom
        }
        drag(right,bottom,right+35f,bottom+23f)
        var cx=0f
        var cy=0f
        var gripY=0f
        onMain {
            val s=checkNotNull(it.document.selection)
            assertTrue("Dragging the corner increases the width",s.rect.width()>width+20f)
            assertEquals("The opposite corner stays fixed",left+83f,s.rect.left,0.1f)
            assertEquals(top+74f,s.rect.top,0.1f)
            cx=s.rect.centerX()
            cy=s.rect.centerY()
            gripY=s.rect.top-34f*it.resources.displayMetrics.density/it.paintCanvas.zoom
        }
        drag(cx,gripY,cx+cy-gripY,cy)
        onMain {
            val s=checkNotNull(it.document.selection)
            // The final drag is released along the horizontal through the centre.
            assertEquals("Clockwise turn from the visible rotation grip",90f,s.rotation,0.2f)
        }
        click("tool_PENCIL")
        var rotated=IntArray(0)
        onMain {
            val doc=it.document
            assertNull("Switching tools commits the floating pixels",doc.selection)
            assertEquals(Color.WHITE,doc.bitmap.getPixel(65,68))
            val x=cx.toInt()
            val y=cy.toInt()
            assertEquals(Color.RED,doc.bitmap.getPixel(x,y-10))
            assertEquals(Color.RED,doc.bitmap.getPixel(x,y+10))
            assertEquals("The red stroke is vertical after rotation",Color.WHITE,doc.bitmap.getPixel(x+10,y))
            rotated=IntArray(240*240)
            doc.bitmap.getPixels(rotated,0,240,0,0,240,240)
        }
        controlCaption("undo",R.string.ui_undo)
        click("undo")
        onMain {
            assertEquals(Color.RED,it.document.bitmap.getPixel(65,68))
            assertEquals(Color.WHITE,it.document.bitmap.getPixel(cx.toInt(),cy.toInt()))
        }
        controlCaption("redo",R.string.ui_redo)
        click("redo")
        onMain {
            val redone=IntArray(240*240)
            it.document.bitmap.getPixels(redone,0,240,0,0,240,240)
            assertArrayEquals("Redo restores every transformed canvas pixel",rotated,redone)
        }
    }

    @Test fun saveAndShareWritesReadablePngBeforeRequestingTheAndroidChooser() {
        exerciseSaveAndSharePng()
        if (Build.VERSION.SDK_INT == 35) {
            chooseAppLanguage("cs")
            assertEquals("cs", context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            // The picker callback can complete before the replacement editor has
            // initialized its document.
            awaitState("Czech editor ready after locale picker") {
                it.startupReady && !it.busy && it.resources.configuration.locales[0].toLanguageTag()=="cs" &&
                    it.window.decorView.hasWindowFocus()
            }
            exerciseSaveAndSharePng(czech = true)
            exerciseCzechCancelledSaveAsKeepsSavedTarget()
        }
    }

    private fun exerciseSaveAndSharePng(czech: Boolean = false) {
        val initialRequests=monitor.requests.size
        val cs = context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        })
        val en = context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })
        fun optionsRoot(): View? = WindowInspector.getGlobalWindowViews().asReversed().firstOrNull {
            it.findViewWithTag<View>("export_filename")?.isShown == true
        }
        fun openOptions() {
            menu("File",if (czech) cs.getString(R.string.ui_save_and_share) else text(R.string.ui_save_and_share))
            if (czech) {
                awaitState("Czech Save and Share options") {optionsRoot() != null}
                onMain { editor ->
                    assertEquals("cs",editor.resources.configuration.locales[0].toLanguageTag())
                    val root=requireNotNull(optionsRoot())
                    val filename=root.findViewWithTag<View>("export_filename")
                    val format=root.findViewWithTag<View>("export_format")
                    for ((view,id) in listOf(filename to R.string.save20_file_name,format to R.string.save20_file_format)) {
                        assertTrue(view.isShown)
                        assertEquals(cs.getString(id),view.contentDescription.toString())
                        assertNotEquals(en.getString(id),view.contentDescription.toString())
                    }
                    val location=root.findViewById<android.widget.Button>(android.R.id.button1)
                    assertTrue(location.isShown)
                    assertEquals(cs.getString(R.string.ui_choose_location),location.text.toString())
                    assertNotEquals(en.getString(R.string.ui_choose_location),location.text.toString())
                }
            }
        }
        onMain {it.document.bitmap.setPixel(5,7,Color.BLUE);if(czech) it.document.edited()}
        if (czech) {
            openOptions()
            val cancel=device.findObject(UiSelector().resourceId("android:id/button2"))
            assertTrue(cancel.waitForExists(5000))
            onMain {
                val button=requireNotNull(optionsRoot()).findViewById<android.widget.Button>(android.R.id.button2)
                assertEquals(cs.getString(R.string.ui_cancel),button.text.toString())
            }
            val bounds=cancel.visibleBounds
            assertFalse(bounds.isEmpty)
            assertTrue(device.click(bounds.centerX(),bounds.centerY()))
            awaitState("cancelled options return to the dirty canvas") {
                !it.busy && optionsRoot()==null && it.window.decorView.hasWindowFocus() && it.document.dirty
            }
            assertEquals("Cancel must not request a picker or share recipient",initialRequests,monitor.requests.size)
            onMain {assertEquals(Color.BLUE,it.document.bitmap.getPixel(5,7))}
        }
        val destination=fixture(if (czech) "device-share-cs.png" else "device-share.png")
        monitor.nextResult.set(resultFor(destination))
        openOptions()
        clickText("PNG") // Open the format spinner, then explicitly choose PNG.
        clickText("PNG")
        positive()
        awaitState("saved image and share request") {!it.busy && monitor.requests.drop(initialRequests).any {request -> request.action==Intent.ACTION_CHOOSER}}
        val create=monitor.requests.drop(initialRequests).single {it.action==Intent.ACTION_CREATE_DOCUMENT}
        assertEquals("image/png",create.type)
        val chooser=monitor.requests.drop(initialRequests).single {it.action==Intent.ACTION_CHOOSER}
        if (czech) {
            val title=chooser.getCharSequenceExtra(Intent.EXTRA_TITLE).toString()
            assertEquals(cs.getString(R.string.ui_share_saved_image),title)
            assertNotEquals(en.getString(R.string.ui_share_saved_image),title)
        }
        val send=chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND,send.action);assertEquals("image/png",send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION!=0)
        val shared=send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content",shared.scheme)
        assertEquals("${context.packageName}.fileprovider",shared.authority)
        assertEquals(shared,send.clipData!!.getItemAt(0).uri)
        for(uri in listOf(uriFor(destination),shared)) {
            val output=context.contentResolver.openInputStream(uri).use {BitmapFactory.decodeStream(it)}
            assertNotNull(output)
            try {
                assertEquals(100,output!!.width);assertEquals(100,output.height)
                assertEquals(Color.BLUE,output.getPixel(5,7));assertEquals(255,Color.alpha(output.getPixel(0,0)))
            } finally {output?.recycle()}
        }
        onMain {
            // Save and Share exports a copy; it does not mark the editable document saved.
            assertEquals("Copy export preserves the initial dirty state",czech,it.document.dirty)
            assertNull(it.lastIoError)
        }
    }

    private fun exerciseCzechCancelledSaveAsKeepsSavedTarget() {
        val cs=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        })
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })
        val destination=fixture("czech-retained-target.png")
        val target=uriFor(destination)
        fun pickerRequests()=monitor.requests.filter {it.action==Intent.ACTION_CREATE_DOCUMENT}
        fun saveAs(filename: String) {
            val command=cs.getString(R.string.save20_title)
            assertNotEquals(en.getString(R.string.save20_title),command)
            menu("File",command)
            awaitState("mounted Czech Save As options") {
                creditDialogRoot()?.findViewWithTag<View>("export_filename")?.isShown==true
            }
            onMain {
                assertEquals("cs",it.resources.configuration.locales[0].toLanguageTag())
                val root=requireNotNull(creditDialogRoot())
                val field=root.findViewWithTag<EditText>("export_filename")
                assertEquals(cs.getString(R.string.save20_file_name),field.contentDescription.toString())
                field.setText(filename)
                val format=root.findViewWithTag<android.widget.Spinner>("export_format")
                assertEquals("PNG",format.selectedItem.toString())
                val location=root.findViewById<android.widget.Button>(android.R.id.button1)
                assertTrue(location.isShown)
                assertEquals(cs.getString(R.string.ui_choose_location),location.text.toString())
            }
            positive()
        }
        fun assertSavedPixel(expected: Int) {
            val bitmap=requireNotNull(context.contentResolver.openInputStream(target).use {BitmapFactory.decodeStream(it)})
            try {
                assertEquals(100,bitmap.width);assertEquals(100,bitmap.height)
                assertEquals(expected,bitmap.getPixel(5,7))
            } finally {bitmap.recycle()}
        }

        val start=pickerRequests().size
        monitor.nextResult.set(resultFor(destination))
        saveAs("czech-retained-target")
        awaitState("first Czech PNG Save As completes") {!it.busy && !it.document.dirty && destination.length()>0}
        val first=pickerRequests().drop(start).single()
        assertEquals("image/png",first.type)
        assertEquals("czech-retained-target.png",first.getStringExtra(Intent.EXTRA_TITLE))
        assertSavedPixel(Color.BLUE)
        val original=destination.readBytes()

        onMain {
            it.document.bitmap.setPixel(5,7,Color.MAGENTA)
            it.document.edited()
            assertTrue(it.document.dirty)
        }
        assertNull("The next external picker must return RESULT_CANCELED",monitor.nextResult.get())
        val badName="draft:day?1"
        val suggestion="draft_day_1.png"
        fun warningRoot(): View?=WindowInspector.getGlobalWindowViews().lastOrNull { root ->
            root.hasWindowFocus() && root.findViewById<TextView>(android.R.id.message)?.isShown==true
        }
        fun tapWarningAction(id: Int) {
            val bounds=Rect()
            awaitState("focused Czech filename-warning action is visible and enabled") {
                val action=warningRoot()?.findViewById<View>(id)
                action?.isEnabled==true && action.isShown && action.getGlobalVisibleRect(Rect())
            }
            onMain {
                val root=requireNotNull(warningRoot())
                val message=root.findViewById<TextView>(android.R.id.message).text.toString()
                assertEquals(cs.getString(R.string.save_filename_replacement,suggestion),message)
                assertNotEquals(en.getString(R.string.save_filename_replacement,suggestion),message)
                for ((buttonId,label) in listOf(android.R.id.button1 to R.string.save_use_filename,
                    android.R.id.button2 to R.string.save_edit_filename)) {
                    val button=root.findViewById<android.widget.Button>(buttonId)
                    assertTrue(button.isShown)
                    assertTrue(button.text.toString().equals(cs.getString(label),ignoreCase=true))
                    assertFalse(button.text.toString().equals(en.getString(label),ignoreCase=true))
                }
                val action=root.findViewById<View>(id)
                assertTrue(action.getGlobalVisibleRect(bounds) && !bounds.isEmpty)
                offsetToScreen(action,bounds)
            }
            assertTrue("Native tap on the focused Czech warning action $id at $bounds",
                device.click(bounds.centerX(),bounds.centerY()))
            instrumentation.waitForIdleSync()
        }
        saveAs(badName)
        awaitState("invalid filename warning precedes the destination picker") {warningRoot()!=null}
        assertEquals(start+1,pickerRequests().size)
        tapWarningAction(android.R.id.button2)
        awaitState("Edit name brings back the original Save As form") {
            val root=creditDialogRoot()
            root?.hasWindowFocus()==true &&
                root.findViewWithTag<EditText>("export_filename")?.text?.toString()==badName &&
                root.findViewWithTag<android.widget.Spinner>("export_format")?.selectedItem?.toString()=="PNG"
        }
        assertEquals("Edit name must not open a destination picker",start+1,pickerRequests().size)
        positive()
        tapWarningAction(android.R.id.button1)
        awaitState("cancelled picker returns to the editor") {
            pickerRequests().size==start+2 && !it.busy && creditDialogRoot()==null && it.window.decorView.hasWindowFocus()
        }
        val cancelled=pickerRequests().last()
        assertEquals("image/png",cancelled.type)
        assertEquals(suggestion,cancelled.getStringExtra(Intent.EXTRA_TITLE))
        assertArrayEquals("Cancel must not write over the prior file",original,destination.readBytes())
        onMain {
            assertTrue("Cancel keeps the edited drawing dirty",it.document.dirty)
            assertEquals(Color.MAGENTA,it.document.bitmap.getPixel(5,7))
            assertNull(it.lastIoError)
        }

        val requestsBeforeSave=monitor.requests.size
        val save=cs.getString(R.string.ui_save)
        assertNotEquals(en.getString(R.string.ui_save),save)
        menu("File",save)
        awaitState("ordinary Save writes to the retained target") {!it.busy && !it.document.dirty}
        assertEquals("Ordinary Save must reuse the original URI without opening another picker",requestsBeforeSave,monitor.requests.size)
        assertSavedPixel(Color.MAGENTA)
        onMain {assertNull(it.lastIoError)}
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun localizedFilenameWarningUsesNativeControlsThroughSaveAs() {
        fun strings(tag: String)=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags(tag))
        })
        val english=strings("en-US")
        val badName="draft:day?1"
        val replacement="draft_day_1.png"
        fun pickerRequests()=monitor.requests.filter {it.action==Intent.ACTION_CREATE_DOCUMENT}
        fun warningRoot(): View?=WindowInspector.getGlobalWindowViews().lastOrNull {root ->
            root.hasWindowFocus() && root.findViewById<TextView>(android.R.id.message)?.isShown==true
        }
        for(tag in listOf("ko-KR","it","pt-BR")) {
            val local=strings(tag)
            chooseAppLanguage(tag)
            awaitState("focused Save As editor in $tag") {
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            val count=pickerRequests().size
            menu("File",local.getString(R.string.save20_title))
            awaitState("visible editable filename in $tag") {
                creditDialogRoot()?.findViewWithTag<View>("export_filename")?.isShown==true
            }
            onMain {
                val root=requireNotNull(creditDialogRoot())
                assertEquals("PNG",root.findViewWithTag<android.widget.Spinner>("export_format").selectedItem.toString())
                root.findViewWithTag<EditText>("export_filename").setText(badName)
            }
            positive()
            awaitState("focused filename warning in $tag") {warningRoot()!=null}
            assertEquals("$tag warning must precede the picker",count,pickerRequests().size)
            val editBounds=Rect()
            onMain {
                val warning=requireNotNull(warningRoot())
                val message=warning.findViewById<TextView>(android.R.id.message).text.toString()
                assertEquals(tag,local.getString(R.string.save_filename_replacement,replacement),message)
                assertNotEquals(tag,english.getString(R.string.save_filename_replacement,replacement),message)
                for((id,label) in listOf(android.R.id.button1 to R.string.save_use_filename,
                    android.R.id.button2 to R.string.save_edit_filename)) {
                    val button=warning.findViewById<Button>(id)
                    val bounds=Rect()
                    assertTrue("$tag action $id must be reachable",button.isShown && button.isEnabled &&
                        button.getGlobalVisibleRect(bounds) && !bounds.isEmpty)
                    assertTrue("$tag action $id uses localized text",
                        button.text.toString().equals(local.getString(label),ignoreCase=true))
                    assertFalse("$tag action $id still falls back to English",
                        button.text.toString().equals(english.getString(label),ignoreCase=true))
                    if(id==android.R.id.button2) {
                        offsetToScreen(button,bounds)
                        editBounds.set(bounds)
                    }
                }
            }
            assertTrue("$tag Edit name receives native input",device.click(editBounds.centerX(),editBounds.centerY()))
            awaitState("Edit name retains entered text in $tag") {
                val root=creditDialogRoot()
                root?.hasWindowFocus()==true &&
                    root.findViewWithTag<EditText>("export_filename")?.text?.toString()==badName
            }
            assertEquals("$tag Edit name must not open a picker",count,pickerRequests().size)
            positive()
            awaitState("filename warning is shown again in $tag") {warningRoot()!=null}
            // Two positive buttons exist in the stacked windows; target the focused warning.
            val useBounds=Rect()
            onMain {
                val use=requireNotNull(warningRoot()).findViewById<Button>(android.R.id.button1)
                assertTrue(use.getGlobalVisibleRect(useBounds) && !useBounds.isEmpty)
                offsetToScreen(use,useBounds)
            }
            assertTrue("$tag Use this name receives native input",device.click(useBounds.centerX(),useBounds.centerY()))
            awaitState("cancelled external picker returns to editor in $tag") {
                pickerRequests().size==count+1 && creditDialogRoot()==null && !it.busy &&
                    it.window.decorView.hasWindowFocus()
            }
            val request=pickerRequests().last()
            assertEquals(tag,"image/png",request.type)
            assertEquals(tag,replacement,request.getStringExtra(Intent.EXTRA_TITLE))
        }
    }

    @Test fun jpegQualityChangesOutputAndEveryAdditionalFormatReachesTheCorrectFilePicker() {
        // Keep the existing JPEG/format journey and test its real Czech controls on API 35.
        val czech=Build.VERSION.SDK_INT==35
        val cs=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        })
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })
        if(czech) {
            chooseAppLanguage("cs")
            assertEquals("cs",context.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            awaitReadyCzechEditor()
        }
        onMain {a ->
            for(y in 0 until 100) for(x in 0 until 100) a.document.bitmap.setPixel(x,y,Color.rgb((x*13+y*7)%256,(x*3+y*29)%256,(x*19+y*5)%256))
        }
        fun jpeg(quality: Int): ByteArray {
            val destination=fixture("device-quality-$quality.jpg")
            monitor.nextResult.set(resultFor(destination))
            val before=monitor.requests.size
            menu("File",activityText(R.string.save20_title))
            assertTrue(device.findObject(UiSelector().className("android.widget.Spinner")).click())
            tapFormatChoice("JPEG")
            val label=if(czech) cs.getString(R.string.ui_quality) else activityText(R.string.ui_quality)
            awaitState("focused JPEG export dialog and native quality control ($quality)") {
                val root=creditDialogRoot()
                root?.hasWindowFocus()==true &&
                    root.findViewWithTag<android.widget.Spinner>("export_format")?.selectedItem?.toString()=="JPEG" &&
                    root.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_quality")
                        ?.number?.isShown==true
            }
            onMain { editor ->
                val slider=requireNotNull(creditDialogRoot()
                    ?.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_quality"))
                val number=slider.number
                if(czech) {
                    assertEquals("cs",editor.resources.configuration.locales[0].toLanguageTag())
                    val shownQuality=slider.slider.progress+slider.minimum
                    assertEquals(cs.getString(R.string.ui_numeric_slider_value,label,shownQuality),number.text.toString())
                    assertEquals(label,slider.slider.contentDescription.toString())
                    assertNotEquals(en.getString(R.string.ui_quality),label)
                }
                number.requestRectangleOnScreen(Rect(0,0,number.width,number.height),true)
            }
            val qualityBounds=Rect()
            awaitState("JPEG quality control visible after scrolling ($quality)") {
                val root=creditDialogRoot()
                val number=root?.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_quality")?.number
                if(root==null || !root.hasWindowFocus() || number==null || !number.isEnabled ||
                    !number.getGlobalVisibleRect(qualityBounds) || qualityBounds.height()<number.height/2) false
                else {offsetToScreen(number,qualityBounds);true}
            }
            assertTrue("Real JPEG quality input tap ($quality)",device.click(qualityBounds.centerX(),qualityBounds.centerY()))
            if(czech) {
                assertTrue("Czech numeric dialog title",device.findObject(UiSelector().text(label)).waitForExists(5000))
                awaitState("visible numeric dialog action") {
                    WindowInspector.getGlobalWindowViews().any { root ->
                        root.findViewWithTag<EditText>("numeric_input")?.isShown==true &&
                            root.findViewById<android.widget.Button>(android.R.id.button1)?.isShown==true
                    }
                }
                onMain {
                    // Assert the mounted native button's label, not the
                    // accessibility selector's theme-transformed text.
                    val root=WindowInspector.getGlobalWindowViews().last {
                        it.findViewWithTag<EditText>("numeric_input")?.isShown==true
                    }
                    val apply=root.findViewById<android.widget.Button>(android.R.id.button1)
                    assertTrue(apply.isShown && apply.isEnabled)
                    assertEquals(cs.getString(R.string.ui_apply),apply.text.toString())
                    assertNotEquals(en.getString(R.string.ui_apply),apply.text.toString())
                }
            }
            setNumber(quality.toString());positive();positive()
            awaitState("JPEG file output") {!it.busy && destination.length()>0}
            val request=monitor.requests.drop(before).single {it.action==Intent.ACTION_CREATE_DOCUMENT}
            assertEquals("image/jpeg",request.type)
            assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
            val output=BitmapFactory.decodeFile(destination.path)
            assertNotNull(output)
            try {assertEquals(100,output.width);assertEquals(100,output.height)} finally {output?.recycle()}
            return destination.readBytes()
        }
        val low=jpeg(20);val high=jpeg(95)
        assertTrue(high.size>low.size);assertFalse(low.contentEquals(high))
        for(format in ImageFormat.values().filter {it.name in listOf("JPEG_XL","WEBP","HEIC","AVIF","BMP","GIF")}) {
            val before=monitor.requests.count {it.action==Intent.ACTION_CREATE_DOCUMENT}
            menu("File",activityText(if(!format.isDerivedExport) R.string.save20_title else R.string.ui_export_as23))
            assertTrue(device.findObject(UiSelector().className("android.widget.Spinner")).click())
            tapFormatChoice(format.label)
            // Confirm the popup actually completed selection. Ignoring a failed
            // UiObject.click can leave it covering the destination button.
            val selected=device.findObject(UiSelector().className("android.widget.Spinner")
                .childSelector(UiSelector().text(format.label)))
            assertTrue("${format.label} is selected in the closed spinner",selected.waitForExists(5000))
            val destinationButton=device.findObject(UiSelector().resourceId("android:id/button1"))
            assertTrue("${format.label} destination button exists",destinationButton.waitForExists(5000))
            assertTrue("${format.label} destination button enabled",destinationButton.isEnabled)
            val bounds=destinationButton.visibleBounds
            assertFalse("${format.label} destination button has visible bounds",bounds.isEmpty)
            // The monitor immediately cancels the external picker. UiObject.click()
            // can then report false despite the tap being handled, because its
            // accessibility-event acknowledgement never arrives. Inject the same
            // physical tap and synchronize on the actual picker request below.
            assertTrue("${format.label} destination tap injected",device.click(bounds.centerX(),bounds.centerY()))
            awaitState("${format.label} picker") {monitor.requests.count {request -> request.action==Intent.ACTION_CREATE_DOCUMENT}==before+1}
            val request=monitor.requests.last {it.action==Intent.ACTION_CREATE_DOCUMENT}
            assertEquals(format.mime,request.type)
            assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
            assertTrue(request.getStringExtra(Intent.EXTRA_TITLE)!!.endsWith(format.extension))
        }
        assertTrue(ImageFormat.values().map {it.name}.containsAll(listOf("WEBP","HEIC","AVIF")))
        onMain {assertNull(it.lastIoError);assertEquals(100,it.document.bitmap.width)}
    }

    @SdkSuppress(minSdkVersion = 35, maxSdkVersion = 35)
    @Test fun czechAsciiExportAppliesInstalledColumnsAndInversionWithoutSavingTheDrawing() {
        val cs=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        })
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        onMain {editor ->
            assertEquals("cs",editor.resources.configuration.locales[0].toLanguageTag())
            for(y in 0 until 100) for(x in 0 until 100)
                editor.document.bitmap.setPixel(x,y,if(x<50) Color.BLACK else Color.WHITE)
            editor.document.edited()
            assertTrue(editor.document.dirty)
        }
        val formatLabel=cs.getString(R.string.formats22_ascii_label)
        val columnsLabel=cs.getString(R.string.formats22_ascii_columns)
        val invertLabel=cs.getString(R.string.formats22_ascii_invert)
        assertNotEquals(en.getString(R.string.formats22_ascii_columns),columnsLabel)
        assertNotEquals(en.getString(R.string.formats22_ascii_invert),invertLabel)
        for(invert in listOf(false,true)) {
            menu("File",cs.getString(R.string.ui_export_as23))
            assertTrue(device.findObject(UiSelector().className("android.widget.Spinner")).click())
            tapFormatChoice(formatLabel)
            awaitState("visible Czech ASCII controls") {
                creditDialogRoot()?.findViewWithTag<View>("export_ascii_invert")?.isShown == true
            }
            if(!invert) checkCzechAsciiTypedWidthInMountedDialog()
            onMain {
                val root=requireNotNull(creditDialogRoot())
                val spinner=root.findViewWithTag<android.widget.Spinner>("export_format")
                assertEquals(formatLabel,spinner.selectedItem.toString())
                val toggle=root.findViewWithTag<android.widget.CheckBox>("export_ascii_invert")
                assertEquals(invertLabel,toggle.text.toString())
                assertFalse("Inversion stays off until explicitly toggled",toggle.isChecked)
                val columns=root.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_ascii_columns")
                val slider=columns.slider
                assertTrue("Czech width slider is mounted and enabled",slider.isShown && slider.isEnabled)
                assertEquals(columnsLabel,slider.contentDescription.toString())
                val initialWidth=slider.progress+columns.minimum
                assertEquals(if(invert) "Reopen at the persisted width" else "Typed width reaches the options slider",
                    if(invert) 64 else 68,initialWidth)
                assertEquals(cs.getString(R.string.ui_numeric_slider_value,columnsLabel,initialWidth),
                    columns.number.text.toString())
                if(!invert) {
                    // Android returns false on a no-op Set Progress. Only the
                    // first pass changes width; the second verifies persistence.
                    val accessibility=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS
                    assertTrue(slider.performAccessibilityAction(accessibility.id,android.os.Bundle().apply {
                        putFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE,
                            (64-columns.minimum).toFloat())
                    }))
                }
                assertEquals(cs.getString(R.string.ui_numeric_slider_value,columnsLabel,64),columns.number.text.toString())
            }
            onMain {
                val root=requireNotNull(creditDialogRoot())
                val columns=root.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_ascii_columns")
                val toggle=root.findViewWithTag<android.widget.CheckBox>("export_ascii_invert")
                assertEquals(64,columns.slider.progress+columns.minimum)
                if(invert) {
                    // Exercise the installed checkbox's accessibility action, not a
                    // screen coordinate that can be obscured by the input method.
                    assertTrue("Invert checkbox is mounted and enabled",toggle.isShown && toggle.isEnabled)
                    val click=android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK
                    assertTrue("Invert checkbox handles accessibility Click",toggle.performAccessibilityAction(click.id,null))
                }
                assertEquals("Invert checkbox reflects the requested export option",invert,toggle.isChecked)
            }
            val destination=fixture("device-cs-ascii-$invert.txt")
            val before=monitor.requests.size
            monitor.nextResult.set(resultFor(destination))
            val exportBounds=Rect()
            val pass=if(invert) "inverted" else "normal"
            fun exportState(): String {
                val root=creditDialogRoot()
                val button=root?.findViewById<android.widget.Button>(android.R.id.button1)
                return "pass=$pass focused=${root?.hasWindowFocus()} shown=${button?.isShown} " +
                    "laidOut=${button?.isLaidOut} ime=${root?.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime())} " +
                    "pickerRequests=${monitor.requests.drop(before).count { it.action==Intent.ACTION_CREATE_DOCUMENT }} " +
                    "pickerResultPending=${monitor.nextResult.get()!=null} outputBytes=${destination.length()}"
            }
            // The numeric dialog, its keyboard and Android's window focus can
            // settle after the underlying Export button becomes isShown. Keep
            // the real touch, but target the focused window after IME teardown.
            awaitState("focused Czech ASCII Export action ($pass)", ::exportState) {
                val root=creditDialogRoot()
                val export=root?.findViewById<android.widget.Button>(android.R.id.button1)
                if(root==null || !root.hasWindowFocus() ||
                    root.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime())!=false ||
                    export==null || !export.isShown || !export.isEnabled || !export.isLaidOut ||
                    !export.getGlobalVisibleRect(exportBounds)) false
                else {
                    offsetToScreen(export,exportBounds)
                    !exportBounds.isEmpty
                }
            }
            assertTrue("Export action tap injected ($pass)",device.click(exportBounds.centerX(),exportBounds.centerY()))
            awaitState("completed Czech ASCII export ($pass)", ::exportState) {!it.busy && destination.length()>0}
            val request=monitor.requests.drop(before).single {it.action==Intent.ACTION_CREATE_DOCUMENT}
            assertEquals("text/plain",request.type)
            assertTrue(request.hasCategory(Intent.CATEGORY_OPENABLE))
            assertTrue(request.getStringExtra(Intent.EXTRA_TITLE)!!.endsWith(".txt"))
            val rows=destination.readLines(Charsets.US_ASCII)
            assertEquals(32,rows.size)
            assertTrue(rows.all {it.length==64})
            for(row in rows) {
                assertEquals(if(invert) ' ' else '@',row[5])
                assertEquals(if(invert) '@' else ' ',row[58])
            }
            onMain {
                assertTrue("Derived export does not mark the drawing saved",it.document.dirty)
                assertEquals(Color.BLACK,it.document.bitmap.getPixel(5,7))
                assertEquals(Color.WHITE,it.document.bitmap.getPixel(95,7))
                assertNull(it.lastIoError)
            }
        }
    }

    @android.annotation.TargetApi(29)
    private fun checkCzechAsciiTypedWidthInMountedDialog() {
        fun inputRoot(): View?=WindowInspector.getGlobalWindowViews().lastOrNull {
            it.isShown && it.findViewWithTag<EditText>("numeric_input")?.isShown==true
        }
        val requestsBefore=monitor.requests.size
        onMain {
            val columns=requireNotNull(creditDialogRoot())
                .findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_ascii_columns")
            assertEquals(100,columns.slider.progress+columns.minimum)
            // Use the mounted widget’s listeners; touch/IME reachability is separate.
            assertTrue(columns.number.isShown && columns.number.performClick())
        }
        awaitState("mounted Czech ASCII numeric dialog") {inputRoot()!=null}
        onMain { editor ->
            val outer=requireNotNull(creditDialogRoot())
            val numeric=requireNotNull(inputRoot())
            assertNotSame(outer,numeric)
            val columns=outer.findViewWithTag<org.catrobat.paintroid.classic.NumericSlider>("export_ascii_columns")
            val input=numeric.findViewWithTag<EditText>("numeric_input")
            val apply=numeric.findViewById<android.widget.Button>(android.R.id.button1)
            assertEquals(editor.getString(R.string.ui_apply),apply.text.toString())
            assertTrue(apply.isShown && apply.isEnabled)
            assertEquals("100",input.text.toString())
            for(invalid in listOf("1,5",(columns.minimum-1).toString(),(columns.maximum+1).toString())) {
                input.setText(invalid)
                assertTrue(apply.performClick())
                assertEquals(editor.getString(R.string.ui_enter_a_number_from_to,columns.minimum,columns.maximum),
                    input.error.toString())
                assertTrue(numeric.isShown)
                assertEquals("Rejected input must not change the width",100,columns.slider.progress+columns.minimum)
            }
            input.setText("68")
            assertTrue(apply.performClick())
            assertEquals(68,columns.slider.progress+columns.minimum)
            assertEquals(editor.getString(R.string.ui_numeric_slider_value,
                editor.getString(R.string.formats22_ascii_columns),68),columns.number.text.toString())
        }
        awaitState("only the numeric dialog closes after Apply") {inputRoot()==null && creditDialogRoot()!=null}
        assertEquals("Editing an option does not open the file picker",requestsBefore,monitor.requests.size)
    }

    @Test fun watercolorShapesAndNumericBrushControlsWorkInTheInstalledRenderer() {
        click("tool_BRUSH");click("brush_size_value")
        setNumber("101");positive()
        assertTrue("Out-of-range input must leave the number dialog open",device.findObject(UiSelector().className(EditText::class.java.name)).exists())
        setNumber("100");positive()
        onMain {assertEquals(100f,it.document.strokeWidth,0f)}

        click("tool_WATERCOLOR")
        onMain {it.document.strokeWidth=20f;it.document.foreground=Color.RED;it.document.watercolorStrength=20}
        drag(20f,40f,80f,40f)
        onMain {
            val pixel=it.document.bitmap.getPixel(50,40)
            assertEquals(255,Color.alpha(pixel));assertTrue(Color.green(pixel) in 1..254)
            assertTrue(it.document.canUndo)
        }
        click("undo")
        onMain {assertEquals(Color.WHITE,it.document.bitmap.getPixel(50,40))}
        for(tool in listOf(PaintTool.HEART,PaintTool.STAR,PaintTool.ARROW)) {
            click("tool_${tool.name}")
            onMain {it.document.foreground=Color.RED;it.document.shapeStyle=1}
            drag(15f,15f,80f,80f)
            onMain {
                val pixels=IntArray(10000);it.document.bitmap.getPixels(pixels,0,100,0,0,100,100)
                assertTrue(tool.name,pixels.count {pixel -> pixel==Color.RED}>150)
                assertTrue(pixels.all {pixel -> Color.alpha(pixel)==255})
            }
            click("undo")
            onMain {assertFalse(it.document.canUndo)}
        }
    }

    @Test fun responsiveCategoriesOpenBesideTheToolStripInBothOrientations() {
        fun position(view: View)=IntArray(2).also {view.getLocationOnScreen(it)}
        try {
            for(landscape in listOf(false,true)) {
                val expected=if(landscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE else android.content.res.Configuration.ORIENTATION_PORTRAIT
                onMain {it.requestedOrientation=if(landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
                awaitState("responsive toolbox orientation") {it.startupReady && it.resources.configuration.orientation==expected && it.paintCanvas.width>0}
                instrumentation.waitForIdleSync()
                for(category in ToolCategory.values()) {
                    onMain {
                        val button=it.window.decorView.findViewWithTag<ToolCategoryButton>("category_${category.name}")
                        if(!button.expanded) assertTrue(button.performClick())
                    }
                    instrumentation.waitForIdleSync()
                    onMain {
                        val root=it.window.decorView
                        val drawer=root.findViewWithTag<View>("tool_scroll")
                        val strip=root.findViewWithTag<View>("primary_tool_scroll")
                        assertTrue(drawer.isShown)
                        if(landscape) {
                            assertEquals(position(strip)[0]+strip.width,position(drawer)[0])
                            assertEquals(position(strip)[1],position(drawer)[1])
                            assertEquals(position(drawer)[0]+drawer.width,position(it.paintCanvas)[0])
                            assertTrue(it.paintCanvas.height>root.height/2)
                        } else {
                            assertEquals(position(strip)[1]+strip.height,position(drawer)[1])
                            assertEquals(root.width,it.paintCanvas.width)
                        }
                        val header=root.findViewWithTag<View>("header_bar")
                        val quick=root.findViewWithTag<View>("quick_actions")
                        assertTrue(position(quick)[1]>=position(header)[1])
                        assertTrue(position(quick)[1]+quick.height<=position(header)[1]+header.height)
                        assertEquals(root.width,position(quick)[0]+quick.width)
                        assertNull(root.findViewWithTag<View>("compact_menu"))
                        for(tab in listOf("View","Draw","File","Edit","Color")) assertTrue(root.findViewWithTag<View>("menu_$tab").isShown)

                    }
                    for(tool in category.tools) {
                        click("tool_${tool.name}")
                        onMain {assertEquals(tool,it.paintCanvas.tool)}
                    }
                    click("category_${category.name}")
                    onMain {assertFalse(it.window.decorView.findViewWithTag<View>("tool_scroll").isShown)}
                }
            }
        } finally {onMain {it.requestedOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}}
    }

    private fun resourcesFor(tag: String)=context.createConfigurationContext(
        android.content.res.Configuration().apply {setLocales(LocaleList.forLanguageTags(tag))}
    ).resources

    @Test fun cursorPositionsUntilVisibleStartControlEnablesRealTouchDrawing() {
        // Exercise the existing native gesture and bitmap contract under the
        // real Czech picker on Android 15, without duplicating that journey.
        val cs = if(Build.VERSION.SDK_INT>=35) {
            chooseAppLanguage("cs")
            awaitReadyCzechEditor()
            resourcesFor("cs")
        } else null
        fun label(id: Int)=cs?.getString(id) ?: text(id)
        fun boundCaption(tag: String,id: Int) {
            if(cs==null) return
            val expected=label(id)
            val english=resourcesFor("en-US").getString(id)
            onMain { editor ->
                val view=checkNotNull(editor.window.decorView.findViewWithTag<TextView>(tag))
                assertNotEquals(english,expected)
                assertEquals(expected,view.text.toString())
                val node=view.createAccessibilityNodeInfo()
                try {assertEquals(expected,(node.contentDescription ?: node.text).toString())}
                finally {node.recycle()}
            }
        }
        menu("View",label(R.string.ui_cursor_drawing32))
        boundCaption("cursor_mode_enabled",R.string.ui_enable_cursor_drawing)
        onMain {
            val toggle=it.window.decorView.findViewWithTag<View>("cursor_mode_enabled")
            assertTrue(toggle is android.widget.Button);assertFalse(toggle is android.widget.CompoundButton)
            val cursor=it.window.decorView.findViewWithTag<View>("command_View_2")
            val grid=it.window.decorView.findViewWithTag<View>("command_View_1")
            assertEquals(cursor.width,cursor.height);assertEquals(grid.height,cursor.height)
        }
        click("cursor_mode_enabled")
        onMain {
            assertTrue("Enabling keeps the options drawer open",it.window.decorView.findViewWithTag<View>("cursor_options").isShown)
            val control=it.window.decorView.findViewWithTag<View>("cursor_draw_toggle")
            assertEquals((64*it.resources.displayMetrics.density+.5f).toInt(),control.height)
        }
        onMain {assertEquals(label(R.string.ui_disable_cursor_drawing33),it.window.decorView.findViewWithTag<android.widget.Button>("cursor_mode_enabled").text.toString())}
        boundCaption("cursor_mode_enabled",R.string.ui_disable_cursor_drawing33)
        boundCaption("cursor_draw_toggle",R.string.ui_cursor_start31)
        onMain {assertTrue(it.paintCanvas.cursorMode);assertFalse(it.paintCanvas.cursorDrawing);it.document.foreground=Color.RED;it.document.strokeWidth=4f}
        // Inject through Android's input dispatcher instead of calling the
        // canvas handler directly; verify a line, not merely an undo entry/dot.
        val coordinates=IntArray(4)
        onMain {
            val location=IntArray(2);it.paintCanvas.getLocationOnScreen(location)
            val from=it.paintCanvas.toScreen(20f,20f);val to=it.paintCanvas.toScreen(40f,40f)
            coordinates[0]=location[0]+from.x.toInt();coordinates[1]=location[1]+from.y.toInt()
            coordinates[2]=location[0]+to.x.toInt();coordinates[3]=location[1]+to.y.toInt()
        }
        assertTrue(device.swipe(coordinates[0],coordinates[1],coordinates[2],coordinates[3],20))
        instrumentation.waitForIdleSync()
        onMain {assertFalse(it.document.canUndo);for(y in 0 until 100) for(x in 0 until 100) assertEquals(Color.WHITE,it.document.bitmap.getPixel(x,y))}
        clickText(label(R.string.ui_cursor_start31))
        boundCaption("cursor_draw_toggle",R.string.ui_cursor_stop31)
        onMain {assertTrue("Start keeps settings open",it.window.decorView.findViewWithTag<View>("cursor_options").isShown)}
        assertTrue(device.swipe(coordinates[2],coordinates[3],coordinates[0],coordinates[1],20))
        instrumentation.waitForIdleSync()
        var drawn=IntArray(0)
        onMain {
            assertTrue(it.document.canUndo);assertTrue(it.paintCanvas.cursorDrawing)
            drawn=IntArray(10000).also {pixels ->it.document.bitmap.getPixels(pixels,0,100,0,0,100,100)}
            val ink=drawn.indices.filter {index ->drawn[index]==Color.RED}
            assertTrue("Cursor must produce a visible line",ink.isNotEmpty())
            assertTrue("Movement must paint beyond the initial dot",ink.maxOf {index ->index%100}-ink.minOf {index ->index%100}>10)
        }
        clickText(label(R.string.ui_cursor_stop31))
        boundCaption("cursor_draw_toggle",R.string.ui_cursor_start31)
        onMain {assertTrue("Stop keeps settings open",it.window.decorView.findViewWithTag<View>("cursor_options").isShown)}
        drag(20f,20f,30f,20f);drag(20f,20f,20f,20f)
        onMain {
            assertFalse(it.paintCanvas.cursorDrawing)
            val moved=IntArray(10000);it.document.bitmap.getPixels(moved,0,100,0,0,100,100)
            assertArrayEquals(drawn,moved)
        }
        click("undo")
        onMain {for(y in 0 until 100) for(x in 0 until 100) assertEquals(Color.WHITE,it.document.bitmap.getPixel(x,y))}
        onMain {
            assertTrue(it.paintCanvas.cursorMagnifier)
            val root=it.window.decorView
            assertTrue(root.findViewWithTag<View>("cursor_settings_panel").isShown)
            assertNull(root.findViewWithTag<View>("cursor_controls"))
            assertNull(root.findViewWithTag<View>("cursor_brush"))
            val tip=it.document.brushTip
            root.findViewWithTag<android.widget.Spinner>("cursor_shape").setSelection(1)
            assertEquals(tip,it.document.brushTip)
        }
        boundCaption("cursor_magnifier_enabled",R.string.ui_show_magnified_drawing_preview)
        click("cursor_magnifier_enabled")
        onMain {assertFalse(it.paintCanvas.cursorMagnifier)}
        if(cs!=null) {
            click("cursor_help")
            val expected=listOf(R.string.ui_cursor_help31,R.string.ui_cursor_tap_hint37,
                R.string.ui_cursor_marker_help31).joinToString("\n\n") {label(it)}
            fun message()=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {
                it.findViewById<TextView>(android.R.id.message)?.takeIf {v -> v.isShown && v.layout!=null}
            }
            awaitState("Czech cursor guidance displayed") {message()!=null}
            onMain {
                val view=checkNotNull(message())
                assertEquals(expected,view.text.toString())
                val layout=checkNotNull(view.layout)
                assertEquals(expected.length,layout.getLineEnd(layout.lineCount-1))
                assertTrue((0 until layout.lineCount).all {line ->layout.getEllipsisCount(line)==0})
            }
            positive()
            awaitState("editor focused after cursor help") {message()==null && it.window.decorView.hasWindowFocus()}
        }
        onMain {it.paintCanvas.zoomAt(5f)}
        click("zoom_fit_view")
        onMain {
            val centre=it.paintCanvas.toScreen(50f,50f)
            val inset=20*it.resources.displayMetrics.density
            assertEquals((it.paintCanvas.width-inset)/2,centre.x,1f)
            assertEquals((it.paintCanvas.height-inset)/2,centre.y,1f)
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechAdvancedColourRejectsInvalidDraftAndAppliesCommaHueAfterRotationAtDoubleText() {
        assertTrue("Only change global font scale on a disposable emulator",
            Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk",ignoreCase=true) ||
                Build.MODEL.contains("Emulator"))
        val previousScale=android.provider.Settings.System.getFloat(
            context.contentResolver,android.provider.Settings.System.FONT_SCALE,1f)
        val font=GalleryViewportDeviceTest()
        val cs=resourcesFor("cs")
        val en=resourcesFor("en-US")
        var originalOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onMain { originalOrientation=it.requestedOrientation }
        fun root()=WindowInspector.getGlobalWindowViews().asReversed().firstOrNull {
            it.findViewWithTag<View>("colour_dialog_holder")?.isShown==true
        }
        fun pressColourFooter(id: Int, labelId: Int) {
            val bounds=Rect()
            awaitState("fully visible Czech colour footer") {
                val window=root() ?: return@awaitState false
                val button=window.findViewById<TextView>(id) ?: return@awaitState false
                if(!window.hasWindowFocus() || !button.isShown || !button.isEnabled ||
                    !button.getGlobalVisibleRect(bounds) ||
                    bounds.width()!=button.width || bounds.height()!=button.height) return@awaitState false
                val text=cs.getString(labelId)
                assertNotEquals(en.getString(labelId),text)
                assertEquals(text,button.text.toString())
                val layout=checkNotNull(button.layout)
                assertTrue((0 until layout.lineCount).all {line ->layout.getEllipsisCount(line)==0})
                offsetToScreen(button,bounds)
                true
            }
            assertTrue(device.click(bounds.centerX(),bounds.centerY()))
            instrumentation.waitForIdleSync()
        }
        fun orient(orientation: Int, native: Int) {
            onMain {it.requestedOrientation=orientation}
            awaitState("Czech orientation and font applied") {
                it.startupReady && !it.busy && it.resources.configuration.orientation==native &&
                    it.resources.configuration.fontScale==2f &&
                    it.resources.configuration.locales[0].toLanguageTag()=="cs"
            }
        }
        val portrait=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val landscape=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        try {
            chooseAppLanguage("cs")
            awaitReadyCzechEditor()
            font.transitionFontScale(2f)
            orient(portrait,android.content.res.Configuration.ORIENTATION_PORTRAIT)
            onMain {it.document.foreground=Color.RED}
            fun open() {
                click("menu_Color")
                click("advanced_colour")
                awaitState("mounted Czech Advanced Colour") {root()?.hasWindowFocus()==true}
            }
            fun hue()=checkNotNull(root()?.findViewWithTag<EditText>("colour_h"))
            val chosen=Color.HSVToColor(floatArrayOf(120.5f,1f,1f))
            open()
            // Seed field contents via EditText to exercise the real watcher.
            // This does not claim IME transcription or field touch reachability.
            onMain {editor ->
                val field=hue()
                field.setText("120,5")
                assertEquals("120,5",field.text.toString())
                assertNull(field.error)
                assertEquals(chosen,editor.document.foreground)
                field.setText("361")
                assertEquals(cs.getString(R.string.ui_colour_component_range,360),field.error.toString())
                assertEquals(chosen,editor.document.foreground)
            }
            pressColourFooter(android.R.id.button1,R.string.ui_use_colour)
            onMain {
                assertNotNull("Invalid hue must not dismiss or commit",root())
                assertNotNull(hue().error)
                hue().setText("120,5")
                assertNull(hue().error)
            }
            orient(landscape,android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            onMain {editor ->
                assertEquals("120,5",hue().text.toString())
                assertEquals(chosen,editor.document.foreground)
            }
            pressColourFooter(android.R.id.button2,R.string.ui_cancel)
            awaitState("Cancel restores the saved colour") {
                root()==null && it.window.decorView.hasWindowFocus() && it.document.foreground==Color.RED
            }

            open()
            onMain {assertEquals(0.0,hue().text.toString().replace(',','.').toDouble(),0.001)}
            onMain {hue().setText("120,5");assertNull(hue().error)}
            pressColourFooter(android.R.id.button1,R.string.ui_use_colour)
            awaitState("Apply keeps the new colour") {
                root()==null && it.window.decorView.hasWindowFocus() && it.document.foreground==chosen
            }
        } finally {
            onMain {
                root()?.findViewById<View>(android.R.id.button2)?.performClick()
                it.requestedOrientation=originalOrientation
            }
            font.transitionFontScale(previousScale)
            awaitReadyCzechEditor()
        }
    }

    @Test fun tappingCursorWithAndroidInputTogglesDrawingWithoutLeavingADot() {
        menu("View",text(R.string.ui_cursor_drawing32));click("cursor_mode_enabled")
        fun tapCursor() {
            awaitState("ready to tap cursor") {!it.busy}
            val target=IntArray(2)
            onMain {
                val state=it.paintCanvas.draftState()
                val cursor=it.paintCanvas.toScreen(state.getDouble("cursor_x").toFloat(),state.getDouble("cursor_y").toFloat())
                it.paintCanvas.getLocationOnScreen(target)
                target[0]+=cursor.x.toInt();target[1]+=cursor.y.toInt()
            }
            assertTrue(device.click(target[0],target[1]));instrumentation.waitForIdleSync()
        }
        tapCursor()
        onMain {
            assertTrue(it.paintCanvas.cursorDrawing);assertFalse(it.document.canUndo)
            assertEquals(text(R.string.ui_cursor_stop31),it.window.decorView.findViewWithTag<View>("cursor_draw_toggle").contentDescription.toString())
        }
        tapCursor()
        onMain {
            assertFalse(it.paintCanvas.cursorDrawing);assertFalse(it.document.canUndo)
            for(y in 0 until 100) for(x in 0 until 100) assertEquals(Color.WHITE,it.document.bitmap.getPixel(x,y))
        }
    }

    @Test fun saveAsJpegXlAndSubsequentSavePreserveEveryCanvasPixel() {
        val width=257;val height=193
        val expected=IntArray(width*height) {i ->val x=i%width;val y=i/width;Color.rgb((x*13+y*7)%256,(x*3+y*29)%256,(x*19+y*5)%256)}
        onMain {
            it.document.newImage(width,height)
            it.document.bitmap.setPixels(expected,0,width,0,0,width,height)
            it.document.edited();it.paintCanvas.fit()
        }
        val destination=fixture("device-lossless.jxl")
        monitor.nextResult.set(resultFor(destination))
        menu("File",text(R.string.save20_title))
        assertTrue(device.findObject(UiSelector().className("android.widget.Spinner")).click())
        assertTrue(device.findObject(UiSelector().text("JPEG XL")).click())
        val lossless=device.findObject(UiSelector().text(text(R.string.ui_lossless_jpeg_xl)))
        assertTrue(lossless.exists());assertTrue(lossless.isChecked)
        positive()
        awaitState("Lossless JPEG XL saved through File Save as") {!it.busy && destination.length()>0}
        assertEquals("image/jxl",monitor.requests.last {it.action==Intent.ACTION_CREATE_DOCUMENT}.type)
        fun checkPixels() {
            assertTrue(JxlCodec.isJxl(destination))
            assertEquals(ImageDimensions(width,height),JxlCodec.dimensions(destination))
            val decoded=JxlCodec.decode(destination,ImageDimensions(width,height),256L*1024*1024)
            try {
                val actual=IntArray(expected.size);decoded.getPixels(actual,0,width,0,0,width,height)
                assertArrayEquals("Every RGB pixel must survive the application's save workflow",expected,actual)
            } finally {decoded.recycle()}
        }
        checkPixels()
        val pickerCount=monitor.requests.count {it.action==Intent.ACTION_CREATE_DOCUMENT}
        expected[0]=Color.MAGENTA
        onMain {assertFalse(it.document.dirty);assertNull(it.lastIoError);it.document.bitmap.setPixel(0,0,Color.MAGENTA);it.document.edited()}
        menu("File",text(R.string.ui_save))
        awaitState("Save updates the original lossless JPEG XL destination") {!it.busy && !it.document.dirty}
        assertEquals(pickerCount,monitor.requests.count {it.action==Intent.ACTION_CREATE_DOCUMENT})
        checkPixels()
    }

    @Test fun lossyJpegXlAndAvifQualityControlsChangeTheEncodedImage() {
        onMain {a ->for(y in 0 until 100) for(x in 0 until 100) a.document.bitmap.setPixel(x,y,Color.rgb((x*13+y*7)%256,(x*3+y*29)%256,(x*19+y*5)%256))}
        for(format in listOf(ImageFormat.JPEG_XL,ImageFormat.AVIF)) {
            val outputs=mutableListOf<ByteArray>()
            for(quality in listOf(20,95)) {
                val destination=fixture("quality-${format.name}-$quality${format.extension}")
                monitor.nextResult.set(resultFor(destination))
                menu("File",text(R.string.save20_title))
                assertTrue(device.findObject(UiSelector().className("android.widget.Spinner")).click())
                assertTrue(device.findObject(UiSelector().text(format.label)).click())
                val lossless=device.findObject(UiSelector().className("android.widget.CheckBox").textContains(format.label))
                assertTrue(lossless.exists());if(lossless.isChecked) assertTrue(lossless.click())
                val qualityButton=device.findObject(UiSelector().className("android.widget.Button").textContains(text(R.string.ui_quality)))
                assertTrue(qualityButton.waitForExists(5000));assertTrue(qualityButton.click())
                setNumber(quality.toString());positive();positive()
                awaitState("${format.label} quality $quality image") {!it.busy && destination.length()>0}
                val decoded=if(format==ImageFormat.JPEG_XL) JxlCodec.decode(destination,ImageDimensions(100,100),256L*1024*1024)
                    else HeifCodec.decode(destination,ImageDimensions(100,100),256L*1024*1024)
                try {assertEquals(100,decoded.width);assertEquals(100,decoded.height)} finally {decoded.recycle()}
                onMain {assertNull(it.lastIoError);assertFalse(it.document.dirty)}
                outputs.add(destination.readBytes())
            }
            assertFalse("${format.label} must use the chosen quality",outputs[0].contentEquals(outputs[1]))
            assertTrue("${format.label} high quality retains more of this detailed pattern",outputs[1].size>outputs[0].size)
        }
    }

    private fun otherImage(label: String) {
        click("menu_Draw")
        onMain {editor ->
            val category=editor.window.decorView.findViewWithTag<ToolCategoryButton>("category_INSERT")
            if(!category.expanded) assertTrue(category.performClick())
        }
        click("insert_other_images");clickText(label)
    }

    @Test fun galleryMenuStartsTheCreditedGalleryActivityWithoutRequiringASeparateEditor() {
        otherImage(text(R.string.ui_catrobat_sticker_gallery))
        awaitState("gallery launch") {monitor.requests.any {request -> request.component?.className==MediaGalleryActivity::class.java.name}}
        val gallery=monitor.requests.single {it.component?.className==MediaGalleryActivity::class.java.name}
        assertEquals(context.packageName,gallery.component!!.packageName)
        onMain {assertEquals(100,it.document.bitmap.width);assertNull(it.lastIoError)}
    }

    @Test @SdkSuppress(minSdkVersion=29)
    fun insertedCreditsStayCollapsedAndCopyExactlyFromSaveAndExport() {
        // Keep the original checks on all supported APIs. On the current
        // API-35 matrix, run them once after the mounted Czech edit checks.
        if(Build.VERSION.SDK_INT==35) checkCzechImageCreditsBackAndCopy()
        else checkSaveAndExportCredits(insertCreditedGalleryFixture())
    }

    @Test @SdkSuppress(minSdkVersion=29)
    fun insertedCreditsRemainOriginalAndCopyableAfterChoosingVerticalEnglish() {
        val expected=insertCreditedGalleryFixture()
        try {
            chooseAppLanguage("en-XV")
            awaitState("vertical English workspace") {
                it.startupReady && !it.busy && it.resources.configuration.locales[0].toLanguageTag()=="en-XV" &&
                    it.window.decorView.findViewWithTag<View>("vertical_status_rail")?.isShown==true
            }
            onMain {
                assertEquals("Canvas width survives locale recreation",100,it.document.bitmap.width)
                assertEquals("Canvas height survives locale recreation",100,it.document.bitmap.height)
                assertEquals(Color.WHITE,it.document.bitmap.getPixel(0,0))
                val selection=it.document.selection
                assertNotNull("Floating insertion survives locale recreation",selection)
                assertEquals(3,selection!!.image.width);assertEquals(2,selection.image.height)
                assertEquals(Color.MAGENTA,selection.image.getPixel(0,0))
                assertEquals(0f,selection.rect.left,0f);assertEquals(0f,selection.rect.top,0f)
                assertEquals(3f,selection.rect.right,0f);assertEquals(2f,selection.rect.bottom,0f)
            }
            checkSaveAndExportCredits(expected,vertical=true)
        } finally {
            var dialogOpen=false;onMain {dialogOpen=creditDialogRoot()!=null}
            if(dialogOpen) {
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitState("credit dialog dismissed before locale restoration") {creditDialogRoot()==null}
            }
            restoreOriginalLanguage()
        }
    }

    private fun checkCzechImageCreditsBackAndCopy() {
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        val original=insertCreditedGalleryFixture()
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        })
        val about=activityText(R.string.ui_about_credits23)
        val credits=activityText(R.string.ui_image_credits)
        assertNotEquals(en.getString(R.string.ui_image_credits),credits)
        fun root(): View?=WindowInspector.getGlobalWindowViews().lastOrNull {
            it.isShown && it.findViewWithTag<View>("gallery_credit_text")?.isShown==true
        }
        fun reopen(expected: String) {
            menu("File",about)
            // The credit entry may be below the fold in the native About list.
            val option=androidx.test.uiautomator.UiScrollable(UiSelector().className(ListView::class.java.name))
            assertTrue("Find Czech Image credits within the About list",option.scrollTextIntoView(credits))
            val region=device.findObject(UiSelector().text(credits)).visibleBounds
            assertFalse("Czech Image credits row is visible",region.isEmpty)
            assertTrue(device.click(region.centerX(),region.centerY()))
            awaitState("Czech image credit editor") {root()!=null}
            onMain {
                val window=requireNotNull(root())
                assertEquals(expected,window.findViewWithTag<EditText>("gallery_credit_text").text.toString())
                assertEquals(it.getString(R.string.gallery_copy_credit),window.findViewWithTag<TextView>("gallery_credit_copy").text.toString())
                assertEquals(it.getString(R.string.ui_save),window.findViewWithTag<TextView>("gallery_credit_save").text.toString())
                assertEquals(it.getString(R.string.ui_done),window.findViewWithTag<TextView>("gallery_credit_done").text.toString())
            }
        }
        fun edit(text: String) {
            onMain {
                requireNotNull(root()).findViewWithTag<EditText>("gallery_credit_text").setText(text)
                assertEquals("The open field is still only a draft",original,it.document.imageCredits.single().text)
            }
        }
        reopen(original)
        edit(original+"\nTento návrh nezachovat.")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitState("Back closed Image credits without a footer action") {root()==null}
        onMain {assertEquals(original,it.document.imageCredits.single().text)}
        reopen(original)
        val revised=original+"\nZměna: oříznuto."
        edit(revised)
        val copyBounds=Rect()
        onMain {
            val button=requireNotNull(root()).findViewWithTag<android.widget.Button>("gallery_credit_copy")
            assertTrue("Visible and enabled Czech attribution Copy",button.isEnabled && button.getGlobalVisibleRect(copyBounds))
            offsetToScreen(button,copyBounds)
        }
        assertTrue(device.click(copyBounds.centerX(),copyBounds.centerY()))
        awaitState("editable Copy saved the note without closing credits") {
            root()!=null && it.document.imageCredits.single().text==revised
        }
        onMain {
            val clip=(it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            assertEquals(revised,requireNotNull(clip).getItemAt(0).text.toString())
            assertTrue("Copy leaves the inserted image pending",it.document.selection?.floating==true)
        }
        dismissClipboardOverlay(waitForAppearance=true)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitState("closed editable credits") {root()==null}
        checkSaveAndExportCredits(revised)
    }

    private fun insertCreditedGalleryFixture(): String {
        // Substitute the remote gallery result only. The installed activity still
        // validates the source, decodes the file, inserts it and retains its credit.
        val source="https://catrobat.org/wp-content/uploads/2025/01/Needle_Yellow.png"
        val title="Artwork 作品"
        val author="Artist 作者 👩🏽‍🎨"
        val authorUrl="https://example.org/artist"
        val licence="https://creativecommons.org/licenses/by-sa/4.0/"
        val providerTerms="https://developer.catrobat.org/pages/legal/licenses/catrobat/"
        val file=File(context.cacheDir,"gallery-device-credit.png").also {it.delete();fixtures.add(it)}
        val image=Bitmap.createBitmap(3,2,Bitmap.Config.ARGB_8888).apply {eraseColor(Color.MAGENTA)}
        try {file.outputStream().use {assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}} finally {image.recycle()}
        var expected=""
        onMain {
            // Publication credit cites the provider page, not the download URL.
            // Resolve UI labels now, then retain these exact bytes across later
            // locale changes, Save/Export rendering and native clipboard copies.
            expected=listOf(it.getString(R.string.gallery_credit_title,title),
                it.getString(R.string.gallery_credit_publisher),
                it.getString(R.string.gallery_credit_source,MediaGalleryActivity.GALLERY),
                author,authorUrl,licence,providerTerms).joinToString("\n")
        }
        monitor.nextResult.set(Intent().putExtra("gallery_file",file.name).putExtra("gallery_source",source)
            .putExtra("gallery_provider","CATROBAT").putExtra("gallery_title",title)
            .putExtra("gallery_author",author).putExtra("gallery_author_url",authorUrl).putExtra("gallery_licence",licence))
        otherImage(activityText(R.string.ui_catrobat_sticker_gallery))
        awaitState("credited gallery image inserted") {!it.busy && it.document.selection?.floating==true}
        onMain {
            assertEquals(100,it.document.bitmap.width);assertEquals(100,it.document.bitmap.height)
            assertEquals(3,it.document.selection!!.image.width);assertEquals(2,it.document.selection!!.image.height)
            assertEquals(Color.MAGENTA,it.document.selection!!.image.getPixel(0,0))
            assertEquals(listOf(source),it.document.imageCredits.map {credit -> credit.source})
            assertEquals(listOf(expected),it.document.imageCredits.map {credit -> credit.text})
            val credit=it.document.imageCredits.single().text
            // Independent provider/legal boundaries complement the full display
            // binding: preserve creator and licence notices without publishing
            // download plumbing or substituting another provider's terms.
            for(notice in listOf(author,authorUrl,licence,providerTerms))
                assertEquals("Provider notice is retained verbatim once: $notice",1,credit.lines().count {line ->line==notice})
            assertTrue("Publication cites the provider page",credit.contains(MediaGalleryActivity.GALLERY))
            assertFalse("Download identity is not publication attribution",credit.contains(source))
            assertFalse("Catrobat attribution must not acquire another licence",credit.contains("CC0"))
            assertNull(it.lastIoError)
        }
        assertFalse("The decoded temporary gallery file is removed",file.exists())
        return expected
    }

    @android.annotation.TargetApi(29)
    private fun checkSaveAndExportCredits(expected: String,vertical: Boolean=false) {
        val requestsBefore=monitor.requests.size
        onMain {
            assertEquals("Inserted attribution survives the current activity",listOf(expected),it.document.imageCredits.map {credit ->credit.text})
            assertNotNull("The credited inserted image is still pending",it.document.selection)
        }
        for(title in listOf(R.string.save20_title,R.string.ui_export_as23)) {
            android.util.Log.i("EditorDeviceTest","Checking credit panel ${activityText(title)}, vertical=$vertical")
            menu("File",activityText(title))
            awaitState("credit-panel dialog layout") {creditDialogRoot()?.height?.let {height ->height>0}==true}
            onMain {
                val root=creditDialogRoot()!!
                if(vertical) assertNotNull("Vertical Save/Export form",root.findViewWithTag<View>("vertical_save_form"))
                val details=root.findViewWithTag<View>("export_credit_details")
                assertNotNull("Save/Export includes the retained document credits",details)
                assertEquals("Each panel starts collapsed",View.GONE,details.visibility)
                assertFalse(root.findViewWithTag<View>("export_copy_credits").isShown)
                (it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("test sentinel","not copied"))
            }
            // Seeding the sentinel also opens the Android 13+ SystemUI preview.
            // Remove it before real taps so it cannot intercept Expand or Copy.
            dismissClipboardOverlay(waitForAppearance=true)
            onMain {
                val clip=(it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                assertEquals("Dismissing the sentinel preview preserves its value","not copied",clip!!.getItemAt(0).text.toString())
                assertNotNull("Dismissing the sentinel preview leaves Save/Export open",creditDialogRoot())
            }
            tapCreditDialogControl("export_toggle_credits")
            onMain {
                val root=creditDialogRoot()!!
                assertEquals(View.VISIBLE,root.findViewWithTag<View>("export_credit_details").visibility)
                val field=root.findViewWithTag<TextView>("export_credit_text")
                assertEquals("Original attribution is retained character for character",expected,field.text.toString())
                assertTrue("Native text remains selectable",field.isTextSelectable)
            }
            tapCreditDialogControl("export_copy_credits")
            onMain {
                val clip=(it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                assertNotNull(clip);assertEquals(1,clip!!.itemCount)
                assertEquals("Copy reaches the real Android clipboard",expected,clip.getItemAt(0).text.toString())
                assertNotNull("Copy leaves the dialog open",creditDialogRoot())
                assertNotNull("Copy does not commit the pending image",it.document.selection)
            }
            dismissClipboardOverlay(waitForAppearance=true)
            onMain {
                val clip=(it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                assertEquals("Dismissing the system preview preserves copied attribution",expected,clip!!.getItemAt(0).text.toString())
                assertNotNull("Dismissing the preview leaves Save/Export open",creditDialogRoot())
            }
            assertEquals("Expand and Copy must not launch a destination or share activity",requestsBefore,monitor.requests.size)
            tapCreditDialogControl("export_toggle_credits")
            onMain {assertEquals(View.GONE,creditDialogRoot()!!.findViewWithTag<View>("export_credit_details").visibility)}
            val cancel=device.findObject(UiSelector().resourceId("android:id/button2"))
            assertTrue("Cancel is visible",cancel.waitForExists(5000))
            val cancelBounds=cancel.visibleBounds
            assertFalse(cancelBounds.isEmpty)
            // A dismissal may not emit UiObject.click's acknowledgement even
            // when Android handled it. Verify the actual resulting window state.
            assertTrue(device.click(cancelBounds.centerX(),cancelBounds.centerY()))
            awaitState("Cancel dismissed Save/Export") {creditDialogRoot()==null}
            onMain {assertNull(creditDialogRoot());assertNotNull(it.document.selection);assertNull(it.lastIoError)}
            assertEquals("Cancellation must not launch a destination",requestsBefore,monitor.requests.size)
            // Expansion is local to one dialog; reopening starts collapsed again.
            menu("File",activityText(title))
            awaitState("reopened credit panel") {creditDialogRoot()!=null}
            onMain {assertEquals(View.GONE,creditDialogRoot()!!.findViewWithTag<View>("export_credit_details").visibility)}
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitState("Back dismissed Save/Export") {creditDialogRoot()==null}
            onMain {assertNull(creditDialogRoot());assertNotNull(it.document.selection)}
            assertEquals("Back must not confirm Save/Export",requestsBefore,monitor.requests.size)
        }
    }

    @android.annotation.TargetApi(29)
    private fun creditDialogRoot(): View?=WindowInspector.getGlobalWindowViews().lastOrNull {
        it.isShown && it.findViewWithTag<View>("export_filename")!=null
    }

    @android.annotation.TargetApi(29)
    private fun tapCreditDialogControl(tag: String) {
        onMain {
            val view=creditDialogRoot()!!.findViewWithTag<View>(tag)
            assertTrue("Shown credit control: $tag",view.isShown)
            view.requestRectangleOnScreen(Rect(0,0,view.width,view.height),true)
        }
        instrumentation.waitForIdleSync()
        val bounds=Rect()
        onMain {
            val view=creditDialogRoot()!!.findViewWithTag<View>(tag)
            assertTrue("Reachable credit control: $tag",view.getGlobalVisibleRect(bounds))
            assertTrue("Usable credit-control height: $tag",bounds.height()>=view.height/2)
            offsetToScreen(view,bounds)
        }
        assertTrue("Real input tap: $tag",device.click(bounds.centerX(),bounds.centerY()))
        instrumentation.waitForIdleSync()
    }

    @android.annotation.TargetApi(29)
    private fun chooseAppLanguage(tag: String) {
        menu("View",activityText(R.string.ui_languages23))
        val bounds=Rect()
        var expectedIndex=-1
        var label=""
        val receivedPosition=AtomicReference<Int?>()
        onMain {
            val tags=it.resources.getStringArray(R.array.app_language_tags).toList()
            assertTrue("Requested locale is selectable: $tag",tag.isEmpty() || tag in tags)
            expectedIndex=if(tag.isEmpty()) 0 else tags.indexOf(tag)+1
            val list=localePickerList(tags.size+1)
            // Observe the original listener; never synthesize a click or change the selection.
            val original=requireNotNull(list.onItemClickListener)
            list.setOnItemClickListener {parent,view,position,id ->
                receivedPosition.set(position)
                android.util.Log.i("LanguagePickerTest","received position=$position label=${(view as? TextView)?.text}")
                original.onItemClick(parent,view,position,id)
            }
            list.setSelection(expectedIndex)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val tags=it.resources.getStringArray(R.array.app_language_tags).toList()
            val list=localePickerList(tags.size+1)
            val row=list.getChildAt(expectedIndex-list.firstVisiblePosition)
            assertNotNull("Locale picker row: $tag",row)
            label=(row as TextView).text.toString()
            assertTrue("Exact requested locale row: $tag",tag.isEmpty() || label.endsWith("[$tag]"))
            assertTrue(row.getGlobalVisibleRect(bounds))
            offsetToScreen(row,bounds)
            android.util.Log.i("LanguagePickerTest","requested=$tag index=$expectedIndex first=${list.firstVisiblePosition} native=$bounds height=${row.height} label=$label")
        }
        // Resolve the exact label again through accessibility, with current screen bounds.
        val choice=device.findObject(UiSelector().className("android.widget.CheckedTextView").text(label))
        assertTrue("Exact accessible locale row: $tag",choice.waitForExists(5000))
        val accessibleBounds=choice.visibleBounds
        assertTrue("Native and accessibility targets agree",Rect.intersects(bounds,accessibleBounds))
        android.util.Log.i("LanguagePickerTest","requested=$tag accessible=$accessibleBounds")
        assertTrue("Choose the visible locale row",choice.click())
        // A no-sync injected touch and an idle queue do not establish the delayed list callback.
        // Observe the actual transition without re-tapping or writing the preference ourselves.
        awaitState("real picker selected $tag") {
            receivedPosition.get()==expectedIndex &&
                it.getSharedPreferences("app-language",0).getString("language-tag",null)==tag
        }
        onMain {
            assertEquals("The real picker selected the requested locale",tag,
                it.getSharedPreferences("app-language",0).getString("language-tag",null))
            assertEquals("The requested adapter row received the tap",expectedIndex,receivedPosition.get())
        }
    }

    @Test @SdkSuppress(minSdkVersion=33)
    fun deviceLanguageRowKeepsTheSystemLabelAcrossRealAppLanguageSwitches() {
        // Read the installed app's manifest-bound platform configuration, not the XML
        // directly. This proves framework discovery, not visibility in a Settings UI.
        val expected=context.resources.getStringArray(R.array.app_language_tags).toList()
        val config=if(Build.VERSION.SDK_INT>=34) LocaleConfig.fromContextIgnoringOverride(context)
            else LocaleConfig(context)
        android.util.Log.i("LanguagePickerTest","platformLocaleConfigStatus=${config.status} " +
            "expected=${expected.joinToString(",")} actual=${config.supportedLocales?.toLanguageTags()}")
        assertEquals("Installed app declares a readable platform locale configuration",
            LocaleConfig.STATUS_SUCCESS,config.status)
        val supported=config.supportedLocales
            ?: throw AssertionError("Successful locale configuration must expose supported locales")
        val actual=(0 until supported.size()).map {supported[it].toLanguageTag()}
        assertTrue("The current picker inventory must not be empty",expected.isNotEmpty())
        assertEquals("Current picker tags are unique",expected.size,expected.toSet().size)
        assertEquals("Platform and picker locale counts match",expected.size,actual.size)
        assertEquals("Platform exposes every exact current picker tag",expected.toSet(),actual.toSet())

        // The repository's emulator fixture boots in en-US. Keep this oracle independent
        // of AppLanguage.deviceDefaultLabel and the app-overridden resource context.
        assertEquals("Controlled emulator device locale","en-US",
            context.getSystemService(LocaleManager::class.java).systemLocales[0].toLanguageTag())
        for(tag in listOf("ja","ar","en-001")) {
            chooseAppLanguage(tag)
            awaitState("resource override $tag") {
                it.startupReady && !it.busy && it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            menu("View",activityText(R.string.ui_languages23))
            onMain {
                val count=it.resources.getStringArray(R.array.app_language_tags).size+1
                localePickerList(count).setSelectionFromTop(0,0)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val count=it.resources.getStringArray(R.array.app_language_tags).size+1
                val list=localePickerList(count)
                assertEquals(0,list.firstVisiblePosition)
                val row=list.getChildAt(0) as TextView
                assertEquals("Device label while app uses $tag","Use device language",row.text.toString())
                assertEquals("en-US",row.textLocale.toLanguageTag())
                android.util.Log.i("LanguagePickerTest","device=en-US app=$tag first=${list.firstVisiblePosition} label=${row.text}")
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitState("picker dismissed after $tag") {
                val count=it.resources.getStringArray(R.array.app_language_tags).size+1
                try {localePickerList(count);false} catch(_: AssertionError) {true}
            }
        }
    }

    @Test @SdkSuppress(minSdkVersion=30)
    fun mixedScriptKoreanUsesItsCatalogueAcrossRealPickerSwitchesAndRotation() {
        var originalOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onMain {originalOrientation=it.requestedOrientation}
        fun assertCatalogue(tag: String,phase: String) {
            val mixed=tag=="ko-Kore-KR"
            val configured=if(mixed) "ko-Kore-KR-anpaint" else "ko-KR"
            val verb=if(mixed) "複寫" else "복사"
            awaitState("$phase exact Korean resource override") {
                it.startupReady && !it.busy &&
                    it.resources.configuration.locales[0].toLanguageTag()==configured
            }
            onMain {
                val preferences=it.getSharedPreferences("app-language",0)
                assertEquals("Public persisted identity",tag,preferences.getString("language-tag",null))
                assertEquals("Public Java default identity",tag,java.util.Locale.getDefault().toLanguageTag())
                if(Build.VERSION.SDK_INT>=33) assertEquals("Public platform identity",tag,
                    it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
                val values=linkedMapOf(
                    "ui_save" to it.getString(R.string.ui_save),
                    "commons_credit_copy_failed" to it.getString(R.string.commons_credit_copy_failed),
                    "commons_credit_copy_failed_reason" to it.getString(R.string.commons_credit_copy_failed_reason,"probe"),
                    "commons_credit_copy_out_of_memory" to it.getString(R.string.commons_credit_copy_out_of_memory))
                assertEquals(if(mixed) "貯藏" else "저장",values["ui_save"])
                assertEquals("이미지 크레딧을 ${verb}할 수 없습니다.",values["commons_credit_copy_failed"])
                assertEquals("이미지 크레딧을 ${verb}할 수 없습니다: probe",values["commons_credit_copy_failed_reason"])
                assertEquals("이미지 크레딧을 ${verb}할 메모리가 부족합니다.",values["commons_credit_copy_out_of_memory"])
                val config=it.resources.configuration
                android.util.Log.i("ExactScriptResourceTest",org.json.JSONObject()
                    .put("api",Build.VERSION.SDK_INT).put("phase",phase).put("requested_tag",tag)
                    .put("persisted_tag",preferences.getString("language-tag",null))
                    .put("configured_tag",config.locales[0].toLanguageTag())
                    .put("default_tag",java.util.Locale.getDefault().toLanguageTag())
                    .put("platform_tag",if(Build.VERSION.SDK_INT>=33)
                        it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags() else org.json.JSONObject.NULL)
                    .put("orientation",config.orientation).put("screen_width_dp",config.screenWidthDp)
                    .put("screen_height_dp",config.screenHeightDp)
                    .put("strings",org.json.JSONObject().apply {values.forEach { (key,value) -> put(key,value) }}).toString())
            }
        }
        try {
            // All selections go through the visible native picker and its original
            // listener. The test never writes a selected preference to make it pass.
            chooseAppLanguage("ko-Kore-KR")
            assertCatalogue("ko-Kore-KR","mixed-selected")
            var beforeWidth=0
            var beforeHeight=0
            var expectedOrientation=0
            onMain {
                val config=it.resources.configuration
                beforeWidth=config.screenWidthDp;beforeHeight=config.screenHeightDp
                val toLandscape=config.orientation!=android.content.res.Configuration.ORIENTATION_LANDSCAPE
                expectedOrientation=if(toLandscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    else android.content.res.Configuration.ORIENTATION_PORTRAIT
                it.requestedOrientation=if(toLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            awaitState("real display rotation changes live resource dimensions") {
                val config=it.resources.configuration
                config.orientation==expectedOrientation && config.screenWidthDp!=beforeWidth &&
                    config.screenHeightDp!=beforeHeight && it.paintCanvas.width>0 && it.paintCanvas.height>0
            }
            assertCatalogue("ko-Kore-KR","mixed-after-rotation")
            chooseAppLanguage("ko-KR")
            assertCatalogue("ko-KR","ordinary-selected")
            chooseAppLanguage("ko-Kore-KR")
            assertCatalogue("ko-Kore-KR","mixed-reselected")
        } finally {onMain {it.requestedOrientation=originalOrientation}}
    }

    private fun restoreOriginalLanguage() {
        instrumentation.runOnMainSync {
            context.getSharedPreferences("app-language",0).edit().putString("language-tag",originalLanguageTag)
                .putBoolean("platform-initialized",true).commit()
            if(Build.VERSION.SDK_INT>=33) context.getSystemService(LocaleManager::class.java)
                .applicationLocales=LocaleList.forLanguageTags(originalLanguageTag)
        }
        instrumentation.waitForIdleSync()
    }

    private fun activityText(id: Int): String {
        var value="";onMain {value=it.getString(id)};return value
    }

    private fun dismissClipboardOverlay(waitForAppearance: Boolean=false) {
        if(Build.VERSION.SDK_INT<33) return
        // Clipboard preview is a separate, nonfocusable SystemUI window. By/UiObject2
        // searches all windows; the old UiSelector only searches the active popup.
        val overlaySelector=By.res("com.android.systemui","clipboard_ui")
        val overlay=if(waitForAppearance) device.wait(Until.findObject(overlaySelector),1500)
            else device.findObject(overlaySelector)
        val showing=instrumentation.uiAutomation.windows.any {it.title?.toString()=="ClipboardOverlay"}
        if(overlay==null && !showing) return
        android.util.Log.i("EditorDeviceTest","Dismissing SystemUI clipboard preview")
        val dismiss=overlay?.findObject(By.res("com.android.systemui","dismiss_button"))
        if(dismiss!=null) {
            val bounds=dismiss.visibleBounds
            assertFalse("Clipboard preview dismiss target",bounds.isEmpty)
            assertTrue("Dismiss only the clipboard preview",device.click(bounds.centerX(),bounds.centerY()))
        }
        // Some platform variants hide the dismiss affordance. Let their bounded
        // preview timeout finish without more taps that could reset that timeout.
        assertTrue("Clipboard preview content is gone",device.wait(Until.gone(overlaySelector),10000)==true)
        awaitState("SystemUI clipboard window removed") {
            instrumentation.uiAutomation.windows.none {window ->window.title?.toString()=="ClipboardOverlay"}
        }
        android.util.Log.i("EditorDeviceTest","SystemUI clipboard preview removed")
    }

    private fun tapFormatChoice(label: String) {
        val bounds=Rect()
        if(Build.VERSION.SDK_INT>=29) {
            var originalSelection=-1
            onMain {
                val list=popupFormatList(label) ?: throw AssertionError("$label popup list")
                originalSelection=creditDialogRoot()!!.findViewWithTag<android.widget.Spinner>("export_format").selectedItemPosition
                val index=(0 until list.count).first {position ->list.getItemAtPosition(position).toString()==label}
                // Scroll only the popup viewport. The Spinner's format changes
                // later through the injected input, not this list highlight.
                list.setSelectionFromTop(index,0)
            }
            awaitState("$label popup row laid out") {popupFormatChoice(label)?.height?.let {height ->height>0}==true}
            onMain {
                val row=popupFormatChoice(label)
                assertNotNull("$label popup row",row)
                row!!.requestRectangleOnScreen(Rect(0,0,row.width,row.height),true)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val row=popupFormatChoice(label)!!
                assertEquals("Scrolling must not select the format",originalSelection,
                    creditDialogRoot()!!.findViewWithTag<android.widget.Spinner>("export_format").selectedItemPosition)
                assertTrue("$label row has a visible native hit target",row.getGlobalVisibleRect(bounds))
                val parentBounds=Rect()
                (row.parent as? View)?.getGlobalVisibleRect(parentBounds)
                offsetToScreen(row,bounds)
                offsetToScreen(row,parentBounds)
                android.util.Log.i("EditorDeviceTest","Format $label rowHeight=${row.height}, screen target=$bounds, parent=$parentBounds")
                assertTrue("$label row is fully reachable after scrolling",bounds.height()>=row.height)
            }
        } else {
            val choice=device.findObject(UiSelector().text(label))
            assertTrue("$label format choice exists",choice.waitForExists(5000))
            bounds.set(choice.visibleBounds)
        }
        assertFalse("$label format choice is visible",bounds.isEmpty)
        assertTrue("$label format tap injected",device.click(bounds.centerX(),bounds.centerY()))
    }

    @android.annotation.TargetApi(29)
    private fun popupFormatList(label: String): ListView? {
        fun find(view: View): ListView? {
            if(view is ListView && view.isShown && (0 until view.count).any {view.getItemAtPosition(it).toString()==label}) return view
            if(view is ViewGroup) for(index in 0 until view.childCount) find(view.getChildAt(index))?.let {return it}
            return null
        }
        return WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {find(it)}
    }

    @android.annotation.TargetApi(29)
    private fun popupFormatChoice(label: String): TextView? {
        fun find(view: View,inList: Boolean=false): TextView? {
            if(inList && view is TextView && view.isShown && view.text.toString()==label) return view
            if(view is ViewGroup) for(index in 0 until view.childCount)
                find(view.getChildAt(index),inList || view is ListView)?.let {return it}
            return null
        }
        return WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {find(it)}
    }

    @android.annotation.TargetApi(29)
    private fun localePickerList(expectedCount: Int): ListView {
        // Native AlertDialog uses a private framework list ID. Locate its
        // visible list by type and the app's actual locale inventory instead.
        fun find(view: View): ListView? {
            if(view is ListView && view.isShown && view.count==expectedCount) return view
            if(view is ViewGroup) for(index in 0 until view.childCount) find(view.getChildAt(index))?.let {return it}
            return null
        }
        return WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {find(it)}
            ?: throw AssertionError("Visible app-language picker list")
    }

    private fun offsetToScreen(view: View,bounds: Rect) {
        // getGlobalVisibleRect is root-relative; injected input uses screen
        // coordinates, including the dialog window's offset from the activity.
        val location=IntArray(2);view.rootView.getLocationOnScreen(location)
        bounds.offset(location[0],location[1])
    }

    @Test fun largestBundledTermsKeepFooterVisibleAndCopyAllTextThroughTheAndroidClipboard() {
        val expected=context.assets.open("legal/THIRD_PARTY_NOTICES.txt").bufferedReader().use {it.readText()}
        assertTrue("Exercise the complete large bundled notice, not a short substitute",expected.length>300000)
        lateinit var dialog: Dialog
        onMain {dialog=LegalInfo.termsDialog(it,text(R.string.ui_third_party_notices),expected);dialog.show()}
        try {
            awaitState("large terms dialog layout") {
                dialog.window!!.decorView.findViewWithTag<View>("terms_actions").height>0
            }
            val footerBounds=Rect()
            onMain {
                val root=dialog.window!!.decorView
                assertEquals(expected,root.findViewWithTag<TextView>("terms_text").text.toString())
                val footer=root.findViewWithTag<View>("terms_actions")
                assertTrue(footer.getGlobalVisibleRect(footerBounds))
                for(tag in listOf("terms_copy","terms_more","terms_done")) {
                    val button=root.findViewWithTag<View>(tag);val visible=Rect()
                    assertSame(footer,button.parent)
                    assertTrue("Visible fixed action: $tag",button.isShown && button.getGlobalVisibleRect(visible))
                    assertTrue("Usable action height: $tag",visible.height()>=button.height/2)
                }
                val scroll=root.findViewWithTag<ScrollView>("terms_scroll")
                assertTrue("Long notice must scroll independently",scroll.canScrollVertically(1))
                scroll.scrollTo(0,scroll.getChildAt(0).height)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val root=dialog.window!!.decorView;val after=Rect()
                assertTrue(root.findViewWithTag<View>("terms_actions").getGlobalVisibleRect(after))
                assertEquals("Scrolling the legal text must not move its actions",footerBounds,after)
                assertTrue(root.findViewWithTag<View>("terms_copy").performClick())
            }
            instrumentation.waitForIdleSync()
            onMain {
                val clipboard=it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip=clipboard.primaryClip
                assertNotNull("Copy all must reach the system clipboard",clip)
                assertEquals(1,clip!!.itemCount)
                assertEquals("The Android clipboard must contain every displayed character",expected,clip.getItemAt(0).text.toString())
                assertTrue(dialog.window!!.decorView.findViewWithTag<View>("terms_done").performClick())
                assertFalse(dialog.isShowing)
            }
            dismissClipboardOverlay(waitForAppearance=true)
        } finally {onMain {dialog.dismiss()}}
    }

    private fun fixture(name: String)=File(File(context.cacheDir,"images").apply {mkdirs()},name).also {it.delete();fixtures.add(it)}
    private fun uriFor(file: File)=FileProvider.getUriForFile(context,"${context.packageName}.fileprovider",file)
    private fun resultFor(file: File)=Intent().setData(uriFor(file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    private fun text(id: Int)=context.getString(id)
    private fun onMain(action: (ClassicPaintActivity)->Unit) {
        val failure=AtomicReference<Throwable?>()
        instrumentation.runOnMainSync {try {action(activity)} catch(error: Throwable) {failure.set(error)}}
        failure.get()?.let {throw it}
    }
    private fun click(tag: String) {
        awaitState("ready for $tag") {!it.busy}
        onMain { editor ->
            val activeTab=when {
                tag=="tool_ZOOM"->"View"
                tag.startsWith("tool_") || tag.startsWith("category_")->"Draw"
                tag.startsWith("colour_") || tag in listOf("foreground_colour","background_colour")->"Color"
                else->null
            }
            activeTab?.let {editor.window.decorView.findViewWithTag<View>("menu_$it").performClick()}
            val tool=PaintTool.values().firstOrNull {tag=="tool_${it.name}"}
            tool?.let {ToolCategory.forTool(it)}?.let {category ->
                val button=editor.window.decorView.findViewWithTag<ToolCategoryButton>("category_${category.name}")
                if(!button.expanded) assertTrue(button.performClick())
            }
        }
        instrumentation.waitForIdleSync()
        onMain {
            val view=it.window.decorView.findViewWithTag<View>(tag)
            assertNotNull(tag,view)
            assertTrue("Control is in an expanded panel: $tag",view.isShown)
            view.requestRectangleOnScreen(Rect(0,0,view.width,view.height),true)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val view=it.window.decorView.findViewWithTag<View>(tag)
            assertTrue("Control is visible after scrolling: $tag",view.getGlobalVisibleRect(Rect()))
            if(view is android.widget.CompoundButton) {
                val before=view.isChecked;view.performClick();assertNotEquals(tag,before,view.isChecked)
            } else assertTrue(tag,view.performClick())
        }
        instrumentation.waitForIdleSync()
    }
    private fun clickText(value: String) {
        val view=device.findObject(UiSelector().text(value))
        val visible=view.waitForExists(5000)
        if(!visible && Build.VERSION.SDK_INT>=29) onMain {editor ->
            // Preserve read-only failure context. Never scroll, retry or synthesize the failed click.
            fun dump(node: View,depth: Int) {
                if(depth>30) return
                val bounds=Rect();val shown=node.getGlobalVisibleRect(bounds)
                if(node is TextView || node is ListView) android.util.Log.e("DialogVisibilityFailure",
                    org.json.JSONObject().put("requested",value).put("class",node.javaClass.name)
                        .put("tag",node.tag).put("shown",shown).put("bounds",bounds.toShortString())
                        .put("width",node.width).put("height",node.height)
                        .put("text",(node as? TextView)?.text)
                        .put("first",(node as? ListView)?.firstVisiblePosition).toString())
                if(node is ViewGroup) for(index in 0 until node.childCount) dump(node.getChildAt(index),depth+1)
            }
            WindowInspector.getGlobalWindowViews().forEach {dump(it,0)}
        }
        assertTrue("Visible control: $value",visible);assertTrue(view.click())
        instrumentation.waitForIdleSync()
    }
    private fun menu(group: String,item: String) {
        click("menu_$group")
        var target: View?=null
        onMain {editor ->
            fun locate(view: View): View? {
                if(view is android.widget.Button && view.text.toString()==item && view.tag?.toString()?.startsWith("command_")==true) return view
                if(view is android.view.ViewGroup) for(i in 0 until view.childCount) locate(view.getChildAt(i))?.let {return it}
                return null
            }
            target=locate(editor.window.decorView);assertNotNull(item,target)
        }
        click(target!!.tag.toString())
    }

    private fun positive() {
        val button=device.findObject(UiSelector().resourceId("android:id/button1"))
        assertTrue("Dialog positive button",button.waitForExists(5000));assertTrue(button.click())
        instrumentation.waitForIdleSync()
    }
    private fun setNumber(value: String) {
        val input=device.findObject(UiSelector().className(EditText::class.java.name))
        assertTrue(input.waitForExists(5000));assertTrue(input.setText(value))
    }
    private fun drag(x1: Float,y1: Float,x2: Float,y2: Float) {
        awaitState("ready to draw") {!it.busy}
        onMain {
            val start=SystemClock.uptimeMillis()
            val points=listOf(Triple(MotionEvent.ACTION_DOWN,x1,y1),Triple(MotionEvent.ACTION_MOVE,(x1+x2)/2,(y1+y2)/2),Triple(MotionEvent.ACTION_UP,x2,y2))
            points.forEachIndexed {index,(action,x,y) ->
                val p=it.paintCanvas.toScreen(x,y)
                MotionEvent.obtain(start,start+index*16,action,p.x,p.y,0).also {event -> it.paintCanvas.dispatchTouchEvent(event);event.recycle()}
            }
        }
        instrumentation.waitForIdleSync()
    }
    private fun awaitReadyCzechEditor() = awaitState("focused, initialized Czech editor after locale change") {
        it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
            it.resources.configuration.locales[0].toLanguageTag()=="cs"
    }

    private fun awaitState(description: String,diagnostic: (() -> String)? = null,condition: (ClassicPaintActivity)->Boolean) {
        val done=CountDownLatch(1);val error=AtomicReference<Throwable?>();val handler=Handler(Looper.getMainLooper())
        val until=SystemClock.uptimeMillis()+15000
        val check=object: Runnable {
            override fun run() {
                try {
                    if(condition(activity)) {done.countDown();return}
                    if(SystemClock.uptimeMillis()<until) {handler.postDelayed(this,25);return}
                    val detail=diagnostic?.invoke()?.let {"; $it"}.orEmpty()
                    error.set(AssertionError("Timed out: $description; last I/O error: ${activity.lastIoError}$detail"))
                } catch(failure: Throwable) {error.set(failure)}
                done.countDown()
            }
        }
        handler.post(check)
        try {assertTrue("Timed out: $description",done.await(16,TimeUnit.SECONDS));error.get()?.let {throw it}}
        finally {handler.removeCallbacks(check)}
    }
    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun yiddishUsesItsWholeCatalogueAcrossRealPickerSwitchesAndRotation() {
        var originalOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onMain {originalOrientation=it.requestedOrientation}
        fun assertCatalogue(tag: String) {
            awaitState("exact public Yiddish or English resource identity") {
                it.startupReady && !it.busy && it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            onMain {
                assertEquals("Public persisted Yiddish identity",tag,
                    it.getSharedPreferences("app-language",0).getString("language-tag",null))
                assertEquals("Public Java default identity",tag,java.util.Locale.getDefault().toLanguageTag())
                assertEquals("Public platform identity",tag,
                    it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
                assertEquals(if(tag=="yi") "אויפֿהיטן" else "Save",it.getString(R.string.ui_save))
                assertEquals(if(tag=="yi") "דאָס בילד ניצט אַ פֿאַרב־פּראָפֿיל וואָס AN Paint קען נאָך נישט קאָנווערטירן. פֿאַרוואַנדלט עס אין אַן sRGB PNG אין אַ רעדאַקטאָר מיט פֿאַרב־פֿאַרוואַלטונג איידער איר פֿירט עס אַרײַן." else "This image uses a color profile that AN Paint cannot convert yet. Convert it to sRGB PNG in a color-managed editor before importing.",
                    it.getString(R.string.save20_unsupported_image_colour))
            }
        }
        try {
            // Real picker/listener only. The compiled ji alias is not a public option.
            chooseAppLanguage("yi")
            assertCatalogue("yi")
            var beforeWidth=0
            var beforeHeight=0
            var expectedOrientation=0
            onMain {
                val config=it.resources.configuration
                beforeWidth=config.screenWidthDp;beforeHeight=config.screenHeightDp
                val toLandscape=config.orientation!=android.content.res.Configuration.ORIENTATION_LANDSCAPE
                expectedOrientation=if(toLandscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    else android.content.res.Configuration.ORIENTATION_PORTRAIT
                it.requestedOrientation=if(toLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            awaitState("real Yiddish display rotation changes live resource dimensions") {
                val config=it.resources.configuration
                config.orientation==expectedOrientation && config.screenWidthDp!=beforeWidth &&
                    config.screenHeightDp!=beforeHeight && it.paintCanvas.width>0 && it.paintCanvas.height>0
            }
            assertCatalogue("yi")
            chooseAppLanguage("en-US")
            assertCatalogue("en-US")
            chooseAppLanguage("yi")
            assertCatalogue("yi")
        } finally {onMain {it.requestedOrientation=originalOrientation}}
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun valencianUsesItsWholeCatalogueAcrossRealPickerSwitchesAndRotation() {
        var originalOrientation=android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onMain {originalOrientation=it.requestedOrientation}
        fun assertCatalogue(tag: String,phase: String) {
            val valencian=tag=="ca-ES-valencia"
            val configured=tag // Script is inferred; public runtime identity is unchanged.
            awaitState("$phase exact Valencian resource override") {
                it.startupReady && !it.busy &&
                    it.resources.configuration.locales[0].toLanguageTag()==configured
            }
            onMain {
                val preferences=it.getSharedPreferences("app-language",0)
                assertEquals("Public persisted identity",tag,preferences.getString("language-tag",null))
                assertEquals("Public Java default identity",tag,java.util.Locale.getDefault().toLanguageTag())
                if(Build.VERSION.SDK_INT>=33) assertEquals("Public platform identity",tag,
                    it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
                val values=linkedMapOf(
                    "ui_save" to it.getString(R.string.ui_save),
                    "save20_unsupported_image_colour" to it.getString(R.string.save20_unsupported_image_colour))
                assertEquals(if(valencian) "Guarda" else "Desa",values["ui_save"])
                assertEquals(if(valencian)
                    "Esta imatge utilitza un perfil de color que AN Paint encara no pot convertir. Convertiu-la a PNG sRGB en un editor amb gestió del color abans d’importar-la."
                    else "Aquesta imatge fa servir un perfil de color que AN Paint encara no pot convertir. Converteix-la a PNG sRGB en un editor amb gestió del color abans d’importar-la.",
                    values["save20_unsupported_image_colour"])
                val config=it.resources.configuration
                android.util.Log.i("ExactScriptResourceTest",org.json.JSONObject()
                    .put("api",Build.VERSION.SDK_INT).put("phase",phase).put("requested_tag",tag)
                    .put("persisted_tag",preferences.getString("language-tag",null))
                    .put("configured_tag",config.locales[0].toLanguageTag())
                    .put("default_tag",java.util.Locale.getDefault().toLanguageTag())
                    .put("platform_tag",if(Build.VERSION.SDK_INT>=33)
                        it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags() else org.json.JSONObject.NULL)
                    .put("orientation",config.orientation).put("screen_width_dp",config.screenWidthDp)
                    .put("screen_height_dp",config.screenHeightDp)
                    .put("strings",org.json.JSONObject().apply {values.forEach { (key,value) -> put(key,value) }}).toString())
            }
        }
        try {
            // All selections go through the visible native picker and its original
            // listener. The test never writes a selected preference to make it pass.
            chooseAppLanguage("ca-ES-valencia")
            assertCatalogue("ca-ES-valencia","valencian-selected")
            var beforeWidth=0
            var beforeHeight=0
            var expectedOrientation=0
            onMain {
                val config=it.resources.configuration
                beforeWidth=config.screenWidthDp;beforeHeight=config.screenHeightDp
                val toLandscape=config.orientation!=android.content.res.Configuration.ORIENTATION_LANDSCAPE
                expectedOrientation=if(toLandscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    else android.content.res.Configuration.ORIENTATION_PORTRAIT
                it.requestedOrientation=if(toLandscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            awaitState("real display rotation changes live resource dimensions") {
                val config=it.resources.configuration
                config.orientation==expectedOrientation && config.screenWidthDp!=beforeWidth &&
                    config.screenHeightDp!=beforeHeight && it.paintCanvas.width>0 && it.paintCanvas.height>0
            }
            assertCatalogue("ca-ES-valencia","valencian-after-rotation")
            chooseAppLanguage("ca")
            assertCatalogue("ca","parent-catalan-selected")
            chooseAppLanguage("ca-ES-valencia")
            assertCatalogue("ca-ES-valencia","valencian-reselected")
        } finally {onMain {it.requestedOrientation=originalOrientation}}
    }


    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun reportedMenuLocalesReachInstalledControlsThroughRealPickerRows() {
        // These three distinct reported cases exercise an explicit script and two
        // ordinary BCP47 catalogues. English restores the control case after each.
        val cases=listOf("yue-Hant","wa","xh")
        for(tag in cases) for(selected in listOf(tag,"en-US")) {
            chooseAppLanguage(selected) // Existing native row tap/original callback helper.
            awaitState("reported locale installed controls $selected") {
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    it.resources.configuration.locales[0].toLanguageTag()==selected
            }
            click("menu_File")
            onMain {editor ->
                val persisted=editor.getSharedPreferences("app-language",0).getString("language-tag",null)
                val platform=editor.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
                fun selectedResources(language: String)=context.createConfigurationContext(
                    android.content.res.Configuration().apply {
                        setLocales(LocaleList.forLanguageTags(language))
                    }).resources
                val expected=selectedResources(selected)
                val english=selectedResources("en-US")
                val expectedFile=expected.getString(R.string.ui_menu_file)
                val expectedSave=expected.getString(R.string.ui_save)
                if(selected!="en-US") {
                    assertNotEquals("File selects a non-English catalogue for $selected",
                        english.getString(R.string.ui_menu_file),expectedFile)
                    assertNotEquals("Save selects a non-English catalogue for $selected",
                        english.getString(R.string.ui_save),expectedSave)
                }
                val tab=editor.window.decorView.findViewWithTag<TextView>("menu_File")
                val command=editor.window.decorView.findViewWithTag<TextView>("command_File_2")
                assertNotNull("Mounted File tab",tab);assertNotNull("Mounted Save command",command)
                val report=org.json.JSONObject().put("requested_tag",selected)
                    .put("persisted_tag",persisted).put("platform_tag",platform)
                    .put("resource_tag",editor.resources.configuration.locales[0].toLanguageTag())
                    .put("expected_file",expectedFile).put("actual_file",tab.text.toString())
                    .put("expected_save",expectedSave).put("actual_save",command.text.toString())
                android.util.Log.i("ReportedMenuLocaleTest",report.toString())
                assertEquals(selected,persisted);assertEquals(selected,platform)
                assertEquals("Independent installed File routing",expectedFile,tab.text.toString())
                assertEquals("Independent installed Save routing",expectedSave,command.text.toString())
                assertTrue("File command is mounted in selected panel",command.isShown)
                for((name,id) in listOf("Draw" to R.string.ui_draw26,"Edit" to R.string.ui_menu_edit,
                        "View" to R.string.ui_menu_view,"Color" to R.string.ui_colour_tab23)) {
                    val control=editor.window.decorView.findViewWithTag<TextView>("menu_$name")
                    assertEquals("Complete selected-resource binding $selected/$name",
                        expected.getString(id),control.text.toString())
                }
            }
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechAssemblyBatchCropUsesSelectedCountsAndAppliesDecimalMarginsOnlyToChosenImages() {
        val cs=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        }).resources
        val en=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        }).resources
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        fun owner()=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<org.catrobat.paintroid.classic.AssemblyActivity>().singleOrNull()
        fun dialog()=WindowInspector.getGlobalWindowViews().asReversed().firstOrNull {
            it.findViewWithTag<TextView>("crop_status")?.isShown==true
        }
        fun tap(find: () -> View?) {
            val hit=Rect()
            onMain {
                val target=checkNotNull(find())
                assertTrue(target.isEnabled)
                target.requestRectangleOnScreen(Rect(0,0,target.width,target.height),true)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val target=checkNotNull(find())
                assertTrue(target.isShown && target.getGlobalVisibleRect(hit) && !hit.isEmpty)
                offsetToScreen(target,hit)
            }
            assertTrue(device.click(hit.centerX(),hit.centerY()))
            instrumentation.waitForIdleSync()
        }
        val width=40
        val height=16
        val inputs=(1..3).map { i ->
            fixture("czech-batch-crop-$i.png").also { file ->
                val bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.RED)
                    file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                } finally { bitmap.recycle() }
            }
        }
        val names=inputs.map { it.name }.toSet()
        menu("File",cs.getString(R.string.ui_image_assembly))
        val initialIds=mutableSetOf<String>()
        awaitState("Czech Assembly ready") {
            owner()?.let { assembly ->
                !assembly.busy && assembly.window.decorView.hasWindowFocus() &&
                    assembly.resources.configuration.locales[0].toLanguageTag()=="cs"
            } == true
        }
        onMain { checkNotNull(owner()).assembly.images.mapTo(initialIds) { it.id } }
        try {
            // Earlier Assembly tests cover PDF/TIFF. Here the picker returns three
            // actual PNGs. Keep the production import and batch crop callbacks.
            monitor.nextResult.set(Intent().apply {
                clipData=ClipData.newUri(context.contentResolver,inputs.first().name,uriFor(inputs.first())).also { clip ->
                    inputs.drop(1).forEach { clip.addItem(ClipData.Item(uriFor(it))) }
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            tap { owner()?.window?.decorView?.findViewWithTag<View>("assembly_add") }
            awaitState("imported three PNGs in Czech Assembly") {
                owner()?.let { assembly ->
                    !assembly.busy && assembly.assembly.images.count { it.name in names }==3
                } == true
            }
            val imported=mutableListOf<String>()
            onMain {
                val images=checkNotNull(owner()).assembly.images
                assertEquals("No unrelated images in the fixture",3,images.size)
                images.mapTo(imported) { it.id }
            }
            fun openCrop() {
                tap { owner()?.window?.decorView?.findViewWithTag<View>("assembly_batch_crop") }
                awaitState("mounted Czech Batch Crop dialog") { dialog()!=null }
            }
            fun status(count: Int, columns: Int) = onMain {
                val view=checkNotNull(dialog()?.findViewWithTag<TextView>("crop_status"))
                val expected=cs.getQuantityString(R.plurals.ui_crop_preview_images,count,columns,height,count)
                assertNotEquals(en.getQuantityString(R.plurals.ui_crop_preview_images,count,columns,height,count),expected)
                assertEquals("Czech selected count $count at width $columns",expected,view.text.toString())
                val node=view.createAccessibilityNodeInfo()
                try { assertEquals(expected,node.text.toString()) } finally { node.recycle() }
            }
            fun checkCrops(firstLeft: Int) = onMain {
                val model=checkNotNull(owner()).assembly
                imported.forEachIndexed { index,id ->
                    val expected=Rect(if(index==0) firstLeft else 0,0,width,height)
                    assertEquals(expected,model.images.single { it.id==id }.crop)
                }
                val reloaded=org.catrobat.paintroid.classic.ImageAssembly(model.directory)
                assertEquals(model.images.associate { it.id to it.crop },reloaded.images.associate { it.id to it.crop })
            }
            fun leaveButton(id: Int) {
                tap { dialog()?.findViewById<View>(id) }
                awaitState("batch clip dialog dismissed") { dialog()==null && owner()?.window?.decorView?.hasWindowFocus()==true }
            }
            openCrop()
            status(3,width)
            tap { dialog()?.findViewWithTag<View>("crop_none") }
            status(0,width)
            tap { dialog()?.findViewWithTag<View>("crop_include_${imported[0]}") }
            status(1,width)
            tap { dialog()?.findViewWithTag<View>("crop_include_${imported[1]}") }
            status(2,width)
            leaveButton(android.R.id.button2)
            checkCrops(0)

            openCrop()
            tap { dialog()?.findViewWithTag<View>("crop_none") }
            tap { dialog()?.findViewWithTag<View>("crop_include_${imported[0]}") }
            tap { dialog()?.findViewWithTag<View>("crop_percent") }
            onMain {
                val field=checkNotNull(dialog()?.findViewWithTag<EditText>("crop_left"))
                field.setText("12,5")
                assertEquals("12,5",field.text.toString())
            }
            // A 12.5% left crop on a 40-pixel image trims five pixels.
            status(1,35)
            leaveButton(android.R.id.button1)
            checkCrops(5)

            // Reuse the three actual imports: cropping made the first image
            // 35 px wide, while the others are still 40 px. The Smallest
            // percentage preset must display 87,5 and apply 35 px to all.
            fun resizeDialog()=WindowInspector.getGlobalWindowViews().asReversed().firstOrNull {
                it.findViewWithTag<EditText>("normalize_value")?.isShown==true
            }
            fun openSameWidth() {
                tap { owner()?.window?.decorView?.findViewWithTag<View>("assembly_same_width") }
                awaitState("mounted Czech Same Width dialog") { resizeDialog()!=null }
                tap { resizeDialog()?.findViewWithTag<View>("normalize_percent") }
                tap { resizeDialog()?.findViewWithTag<View>("normalize_smallest") }
                onMain {
                    val root=checkNotNull(resizeDialog())
                    val field=root.findViewWithTag<EditText>("normalize_value")
                    assertEquals("Czech percent preset uses a decimal comma","87,5",field.text.toString())
                    assertEquals(cs.getString(R.string.ui_normalize_width_input_percent,40),field.contentDescription.toString())
                    val apply=root.findViewById<Button>(android.R.id.button1)
                    assertTrue(apply.isEnabled)
                    assertEquals(cs.getString(R.string.ui_apply_to_all),apply.text.toString())
                }
            }
            openSameWidth()
            tap { resizeDialog()?.findViewById<View>(android.R.id.button2) }
            awaitState("normalization cancelled") { resizeDialog()==null && owner()?.window?.decorView?.hasWindowFocus()==true }
            onMain { assertTrue(checkNotNull(owner()).assembly.images.all { it.normalization==null }) }
            openSameWidth()
            tap { resizeDialog()?.findViewById<View>(android.R.id.button1) }
            awaitState("normalization applied") { resizeDialog()==null && owner()?.window?.decorView?.hasWindowFocus()==true }
            onMain {
                val model=checkNotNull(owner()).assembly
                val saved=org.catrobat.paintroid.classic.ImageAssembly(model.directory)
                imported.forEachIndexed { index,id ->
                    val expected=ImageDimensions(35,if(index==0) 16 else 14)
                    assertEquals(expected,model.images.single { it.id==id }.placedSize)
                    assertEquals(expected,saved.images.single { it.id==id }.placedSize)
                }
            }
            checkCrops(5)
        } finally {
            onMain {
                dialog()?.findViewById<View>(android.R.id.button2)?.performClick()
                owner()?.let { assembly ->
                    assembly.assembly.images.map { it.id }.filterNot(initialIds::contains).forEach(assembly.assembly::remove)
                    assembly.finish()
                }
            }
            awaitReadyCzechEditor()
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechAssemblyKeepsTraySortSeparateFromCanvasAndExportOrder() {
        val cs=resourcesFor("cs")
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        fun owner()=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<AssemblyActivity>().singleOrNull()
        fun root()=owner()?.window?.decorView
        fun dialog()=WindowInspector.getGlobalWindowViews().asReversed().firstOrNull {
            it.findViewWithTag<EditText>("assembly_position_x")?.isShown==true
        }
        fun tap(find: () -> View?) {
            val hit=Rect()
            onMain {
                val view=checkNotNull(find()); assertTrue(view.isEnabled && view.isShown)
                view.requestRectangleOnScreen(Rect(0,0,view.width,view.height),true)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val view=checkNotNull(find())
                assertTrue(view.getGlobalVisibleRect(hit) && !hit.isEmpty)
                offsetToScreen(view,hit)
            }
            assertTrue(device.click(hit.centerX(),hit.centerY()))
            instrumentation.waitForIdleSync()
        }
        fun control(tag: String)=tap { root()?.findViewWithTag<View>(tag) }
        fun boardTap(x: Int,y: Int) {
            val point=IntArray(2)
            onMain {
                val board=checkNotNull(owner()).board
                val local=board.toScreen(x.toFloat(),y.toFloat())
                assertTrue(local.x>=0 && local.x<board.width && local.y>=0 && local.y<board.height)
                board.getLocationOnScreen(point)
                point[0]+=local.x.roundToInt(); point[1]+=local.y.roundToInt()
            }
            assertTrue(device.click(point[0],point[1]))
            instrumentation.waitForIdleSync()
        }
        val inputs=listOf("placement-Z.png" to Color.RED,"placement-A.png" to Color.BLUE).map { (name,color) ->
            fixture(name).also { file ->
                val bitmap=Bitmap.createBitmap(40,20,Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
                try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
                finally { bitmap.recycle() }
            }
        }
        menu("File",cs.getString(R.string.ui_image_assembly))
        awaitState("Czech assembly and board ready") {
            owner()?.let { !it.busy && it.board.width>0 && it.window.decorView.hasWindowFocus() &&
                it.resources.configuration.locales[0].toLanguageTag()=="cs" }==true
        }
        val initial=mutableSetOf<String>()
        onMain { checkNotNull(owner()).assembly.images.mapTo(initial) { it.id } }
        assertTrue("No prior assembly images",initial.isEmpty())
        try {
            monitor.nextResult.set(Intent().apply {
                clipData=ClipData.newUri(context.contentResolver,inputs[0].name,uriFor(inputs[0])).also {
                    it.addItem(ClipData.Item(uriFor(inputs[1])))
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            control("assembly_add")
            awaitState("both Czech assembly inputs imported") {
                owner()?.let { !it.busy && it.assembly.images.size==2 }==true
            }
            val ids=mutableListOf<String>()
            onMain {
                val loaded=checkNotNull(owner())
                assertEquals(inputs.map { it.name },loaded.assembly.images.map { it.name })
                loaded.assembly.images.mapTo(ids) { it.id }
                val tray=loaded.window.decorView.findViewWithTag<ViewGroup>("assembly_thumbnails")
                assertEquals("Assembly tray sorts by name, not import order","assembly_item_${ids[1]}",tray.getChildAt(0).tag)
            }
            val red=ids[0]; val blue=ids[1]
            fun model()=checkNotNull(owner()).assembly
            val link=Attachment(red,SnapEdge.RIGHT)
            control("assembly_item_$red")
            boardTap(0,0)
            control("assembly_item_$blue")
            boardTap(40,0)
            onMain {
                assertEquals(link,model().images.single { it.id==blue }.attachment)
                assertEquals(Rect(40,0,80,20),model().layout()[blue])
            }
            control("assembly_item_$red")
            fun move(button: Int) {
                control("assembly_position")
                awaitState("Czech exact placement editor open") { dialog()!=null }
                onMain {
                    val field=checkNotNull(dialog()?.findViewWithTag<EditText>("assembly_position_x"))
                    assertEquals(cs.getString(R.string.ui_assembly_target_x),field.contentDescription.toString())
                    field.setText("30")
                }
                tap { dialog()?.findViewById<View>(button) }
                awaitState("exact placement editor dismissed") { dialog()==null && root()?.hasWindowFocus()==true }
            }
            move(android.R.id.button2)
            onMain {
                assertEquals(link,model().images.single { it.id==blue }.attachment)
                assertEquals(Rect(0,0,40,20),model().layout()[red])
            }
            move(android.R.id.button1)
            fun checkMoved()=onMain {
                assertEquals(Rect(30,0,70,20),model().layout()[red])
                assertEquals(Rect(40,0,80,20),model().layout()[blue])
                assertNull(model().images.single { it.id==blue }.attachment)
                val saved=ImageAssembly(model().directory)
                assertEquals(model().layout(),saved.layout())
                assertEquals(ImagePosition(40,0),saved.images.single { it.id==blue }.position)
            }
            checkMoved()
            control("assembly_undo")
            onMain { assertEquals(link,model().images.single { it.id==blue }.attachment) }
            control("assembly_redo")
            checkMoved()
            boardTap(60,10)
            onMain { assertEquals("Blue wins the overlap hit test",blue,checkNotNull(owner()).board.selectedId) }
            val destination=fixture("placement-output.png")
            val prior=monitor.requests.size
            monitor.nextResult.set(resultFor(destination))
            control("assembly_save")
            awaitState("Czech Assembly saved PNG") {
                owner()?.let { !it.busy && destination.length()>0 }==true
            }
            assertEquals("image/png",monitor.requests.drop(prior).single { it.action==Intent.ACTION_CREATE_DOCUMENT }.type)
            val bitmap=checkNotNull(BitmapFactory.decodeFile(destination.path))
            try {
                assertEquals(80,bitmap.width); assertEquals(20,bitmap.height)
                assertEquals(Color.RED,bitmap.getPixel(35,10))
                assertEquals(Color.BLUE,bitmap.getPixel(60,10))
            } finally { bitmap.recycle() }
        } finally {
            onMain {
                dialog()?.findViewById<View>(android.R.id.button2)?.performClick()
                owner()?.let { work ->
                    work.assembly.images.map { it.id }.filterNot(initial::contains).forEach(work.assembly::remove)
                    work.finish()
                }
            }
        }
    }

    private fun helpLocaleContext(tag: String) =
        context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags(tag))
        })

    private fun activeHelpMessage(): TextView?=WindowInspector.getGlobalWindowViews().asReversed().firstNotNullOfOrNull {root ->
        root.findViewById<TextView>(android.R.id.message)?.takeIf {it.isShown && it.layout!=null}
    }
    private fun visibleHelpView(view: View): Rect?=Rect().takeIf {
        view.isShown && view.getGlobalVisibleRect(it) && !it.isEmpty
    }?.also {offsetToScreen(view,it)}

    private fun assertInstalledHelp(localized: Context, tag: String, resource: Int, route: String) {
        val expected=localized.getString(resource)
        assertNotEquals(helpLocaleContext("en-US").getString(resource),expected)
        awaitState("native $tag $route Help message") {activeHelpMessage()!=null}
        var region=Rect()
        onMain {
            val field=requireNotNull(activeHelpMessage())
            assertEquals("complete $tag text from the installed $route route",expected,field.text.toString())
            val layout=requireNotNull(field.layout)
            assertEquals("native layout includes the end of the Help text",expected.length,layout.getLineEnd(layout.lineCount-1))
            assertTrue("no Help line is ellipsized",(0 until layout.lineCount).all {layout.getEllipsisCount(it)==0})
            region=requireNotNull(visibleHelpView(field))
        }
        fun finalLineVisible(): Boolean {
            val field=activeHelpMessage() ?: return false
            val layout=field.layout ?: return false
            val bounds=visibleHelpView(field) ?: return false
            val y=IntArray(2);field.getLocationOnScreen(y)
            val line=layout.lineCount-1
            val start=y[1]+field.totalPaddingTop+layout.getLineTop(line)-field.scrollY
            val end=y[1]+field.totalPaddingTop+layout.getLineBottom(line)-field.scrollY
            region=bounds
            return start>=bounds.top && end<=bounds.bottom
        }
        var reached=false
        for(attempt in 0..9) {
            onMain {reached=finalLineVisible()}
            if(reached) break
            assertTrue("Help has a usable native scroll area",region.height()>=50)
            assertTrue(device.swipe(region.centerX(),region.bottom-15,region.centerX(),region.top+15,18))
            instrumentation.waitForIdleSync()
        }
        assertTrue("the last $tag Help line is physically reachable by scrolling: $route",reached)
        val dismiss=Rect()
        onMain {
            val root=requireNotNull(activeHelpMessage()).rootView
            val ok=requireNotNull(root.findViewById<android.widget.Button>(android.R.id.button1))
            assertEquals("$tag OK label in $route Help",localized.getString(R.string.ui_ok),ok.text.toString())
            assertTrue("native OK is enabled and clickable in $route Help",ok.isEnabled && ok.isClickable)
            dismiss.set(requireNotNull(visibleHelpView(ok)) {"Visible OK in $route Help"})
            assertEquals("full OK height visible in $route Help: $dismiss",ok.height,dismiss.height())
            assertEquals("full OK width visible in $route Help: $dismiss",ok.width,dismiss.width())
        }
        // Tap the active Help window's own button, not an unscoped
        // accessibility selector that may return stale bounds after a swipe.
        assertTrue("native OK tap in $route Help: $dismiss",device.click(dismiss.centerX(),dismiss.centerY()))
        awaitState("closed $route Help") {activeHelpMessage()==null}
        android.util.Log.i("InstalledActiveHelp","route=$route locale=$tag complete=true finalLineVisible=true")
    }

    private fun assertInstalledAssemblyHelp(localized: Context, tag: String) {
        val helpLabel=localized.getString(R.string.ui_how_to_use)
        menu("File",localized.getString(R.string.ui_image_assembly))
        fun assembly()=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<org.catrobat.paintroid.classic.AssemblyActivity>().singleOrNull()
        awaitState("actual $tag Assembly launched from File") {
            assembly()?.window?.decorView?.findViewWithTag<View>("assembly_help")?.isShown==true
        }
        val target=Rect()
        onMain {
            val activity=requireNotNull(assembly())
            assertEquals(tag,activity.resources.configuration.locales[0].toLanguageTag())
            val button=activity.window.decorView.findViewWithTag<TextView>("assembly_help")
            assertEquals(helpLabel,button.text.toString())
            button.requestRectangleOnScreen(Rect(0,0,button.width,button.height),true)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val button=requireNotNull(assembly()).window.decorView.findViewWithTag<TextView>("assembly_help")
            target.set(requireNotNull(visibleHelpView(button)))
        }
        assertTrue("native Assembly Help tap",device.click(target.centerX(),target.centerY()))
        instrumentation.waitForIdleSync()
        assertInstalledHelp(localized,tag,R.string.ui_add_up_to_20_images_with_android_s,"assembly")
        // Alert dismissal and restoration of the underlying Window's input
        // focus are separate events; Back must target Assembly, not its dialog.
        awaitState("Assembly owns input focus after closing Help") {
            assembly()?.let {owner -> !owner.busy && owner.window.decorView.hasWindowFocus()}==true
        }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitState("editor resumes after $tag Assembly Help") {
            assembly()==null && it.startupReady && !it.busy && it.window.decorView.hasWindowFocus()
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechEditorAndAssemblyHelpReachTheirCompleteInstalledText() {
        val cs=helpLocaleContext("cs")
        chooseAppLanguage("cs")
        awaitReadyCzechEditor()
        val helpLabel=cs.getString(R.string.ui_how_to_use)
        assertNotEquals(helpLocaleContext("en-US").getString(R.string.ui_how_to_use),helpLabel)
        menu("File",helpLabel)
        assertInstalledHelp(cs,"cs",R.string.ui_help23,"editor")
        assertInstalledAssemblyHelp(cs,"cs")
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun correctedLocalesOpenCanonicalAssemblyHelpThroughTheNativePicker() {
        // The installed consumer must render the current canonical resource.
        // Wording review is separate, so legitimate translation edits never
        // require maintaining copies of approved text in this test.
        val english=helpLocaleContext("en-US").getString(R.string.ui_add_up_to_20_images_with_android_s)
        for (tag in listOf("de", "fr", "it", "pt-PT", "pt-BR", "id", "pl", "sv", "da")) {
            val localized=helpLocaleContext(tag)
            val expected=localized.getString(R.string.ui_add_up_to_20_images_with_android_s)
            assertTrue("$tag Assembly Help resource is not empty",expected.isNotBlank())
            assertNotEquals("$tag Assembly Help must not fall back to English",english,expected)
            chooseAppLanguage(tag)
            awaitState("focused, initialized $tag editor after locale change") {
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            assertInstalledAssemblyHelp(localized,tag)
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun correctedAssemblyMemoryWarningsReachTheNativeDialog() {
        val warning=R.string.ui_assembly_source_memory_floor
        val english=helpLocaleContext("en-US").getString(warning)
        val minimum=ImageDimensions(1,1)
        val source=fixture("assembly-memory-minimum.png")
        val bitmap=Bitmap.createBitmap(1,1,Bitmap.Config.ARGB_8888)
        try {
            source.outputStream().use {assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        } finally {bitmap.recycle()}
        val bytes=source.readBytes()
        val fixture=AssemblyImage("memory-minimum",source,source.name,null,minimum,position=ImagePosition(0,0))
        fun assembly()=ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<AssemblyActivity>().singleOrNull()
        val showOutput=AssemblyActivity::class.java.getDeclaredMethod("outputSizeDialog",
            AssemblyRenderer::class.java,Boolean::class.javaPrimitiveType!!,ImageDimensions::class.java)
            .apply {isAccessible=true}
        for(tag in listOf("tok","se","yua")) {
            val localized=helpLocaleContext(tag)
            val expected=localized.getString(warning)
            assertTrue("$tag has its own complete memory warning",expected.isNotBlank())
            assertNotEquals("$tag must not show the English fallback",english,expected)
            chooseAppLanguage(tag)
            awaitState("focused $tag editor before opening Assembly") {
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    it.resources.configuration.locales[0].toLanguageTag()==tag
            }
            menu("File",localized.getString(R.string.ui_image_assembly))
            try {
                awaitState("focused $tag Assembly opened through the File menu") {
                    assembly()?.let {owner -> !owner.busy && owner.window.decorView.hasWindowFocus() &&
                        owner.resources.configuration.locales[0].toLanguageTag()==tag}==true
                }
                lateinit var beforeImages: List<AssemblyImage>
                lateinit var beforeLayout: Map<String,Rect>
                onMain {
                    val owner=requireNotNull(assembly())
                    beforeImages=owner.assembly.images.toList()
                    beforeLayout=owner.assembly.layout()
                    val budget=ImageMemoryPolicy.forDevice(owner).workingBytes
                    assertTrue(budget>0)
                    // Keep actual allocations tiny and drive the real dialog with a renderer
                    // that fails admission only when its resident work is included.
                    val geometry=mapOf(fixture.id to Rect(0,0,1,1))
                    assertTrue(AssemblyRenderer(owner,listOf(fixture),geometry,0).fits(minimum))
                    // The policy resamples available system memory on each call.
                    // Its API 35 working budget cannot exceed twice the VM max heap.
                    val residentPixelsAboveBudget=Runtime.getRuntime().maxMemory()/2+1024*1024L
                    val renderer=AssemblyRenderer(owner,listOf(fixture),geometry,residentPixelsAboveBudget)
                    assertFalse("$tag minimum must exceed the live budget with the synthetic resident pixels",renderer.fits(minimum))
                    assertNull(renderer.suggested())
                    showOutput.invoke(owner,renderer,false,null)
                }
                awaitState("localized $tag assembly memory dialog") {
                    val field=activeHelpMessage()
                    field!=null && field.text.toString()==expected && field.rootView.hasWindowFocus()
                }
                val region=Rect()
                var endVisible=false
                repeat(6) {
                    if (!endVisible) {
                        onMain {
                            val field=requireNotNull(activeHelpMessage())
                            val layout=requireNotNull(field.layout)
                            region.set(requireNotNull(visibleHelpView(field)))
                            val location=IntArray(2)
                            field.getLocationOnScreen(location)
                            val top=location[1]+field.totalPaddingTop-field.scrollY
                            val last=layout.lineCount-1
                            endVisible=top+layout.getLineTop(last)>=region.top &&
                                top+layout.getLineBottom(last)<=region.bottom
                        }
                        if (!endVisible && it<5) {
                            assertTrue("Visible warning scroll area: $region",region.height()>44)
                            assertTrue(device.swipe(region.centerX(),region.bottom-16,region.centerX(),region.top+16,16))
                            instrumentation.waitForIdleSync()
                        }
                    }
                }
                assertTrue("$tag warning's last line is visible",endVisible)
                val dismiss=Rect()
                onMain {
                    val field=requireNotNull(activeHelpMessage())
                    val layout=requireNotNull(field.layout)
                    assertEquals(expected.length,layout.getLineEnd(layout.lineCount-1))
                    assertTrue((0 until layout.lineCount).none {layout.getEllipsisCount(it)>0})
                    assertNull(field.rootView.findViewWithTag<EditText>("assembly_size_width"))
                    val ok=requireNotNull(field.rootView.findViewById<Button>(android.R.id.button1))
                    assertEquals(localized.getString(R.string.ui_ok),ok.text.toString())
                    assertTrue(ok.isEnabled && ok.isClickable)
                    dismiss.set(requireNotNull(visibleHelpView(ok)))
                }
                assertTrue(device.click(dismiss.centerX(),dismiss.centerY()))
                awaitState("$tag assembly returns unchanged after OK") {
                    activeHelpMessage()==null && assembly()?.window?.decorView?.hasWindowFocus()==true
                }
                onMain {
                    val owner=requireNotNull(assembly())
                    assertEquals(beforeImages,owner.assembly.images)
                    assertEquals(beforeLayout,owner.assembly.layout())
                }
                assertArrayEquals(bytes,source.readBytes())
            } finally {
                onMain {assembly()?.finish()}
            }
            awaitState("editor regained focus after $tag Assembly") {
                assembly()==null && it.startupReady && !it.busy && it.window.decorView.hasWindowFocus()
            }
        }
    }

    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun czechPickerFitUsesNativeAccessibleControlAndPreservesImageAcrossRotation() {
        assertTrue("This test changes font scale only on a disposable emulator",
            Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk",ignoreCase=true) ||
                Build.MODEL.contains("Emulator"))
        chooseAppLanguage("cs")
        val expected=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        }).getString(R.string.ui_fit_entire_canvas_in_view)
        val english=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("en-US"))
        }).getString(R.string.ui_fit_entire_canvas_in_view)
        assertNotEquals("Czech Fit resource must not fall back to English",english,expected)
        var originalOrientation=0
        val pixels=IntArray(120*80) {index ->
            if(index%120 in 20..58 && index/120 in 30..42) Color.BLUE else Color.WHITE
        }
        onMain {originalOrientation=it.requestedOrientation}
        val originalFontScale=android.provider.Settings.System.getFloat(context.contentResolver,
            android.provider.Settings.System.FONT_SCALE,1f)
        val font=GalleryViewportDeviceTest()
        val panelExpected=context.createConfigurationContext(android.content.res.Configuration().apply {
            setLocales(LocaleList.forLanguageTags("cs"))
        }).getString(R.string.ui_fit)
        val clippedProfiles=mutableListOf<String>()
        fun verifyProfile(landscape: Boolean, scale: Float) {
            val orientation=if(landscape) android.content.res.Configuration.ORIENTATION_LANDSCAPE
                else android.content.res.Configuration.ORIENTATION_PORTRAIT
            onMain {it.requestedOrientation=if(landscape) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT}
            awaitState("installed Czech Fit profile landscape=$landscape fontScale=$scale") {
                val config=it.resources.configuration
                it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                    config.orientation==orientation && config.locales[0].toLanguageTag()=="cs" &&
                    kotlin.math.abs(config.fontScale-scale)<.001f &&
                    it.paintCanvas.width>0 && it.paintCanvas.height>0
            }
            instrumentation.waitForIdleSync()
            onMain {
                val config=it.resources.configuration
                assertEquals("Mounted editor uses the requested font scale",scale,config.fontScale,0.001f)
                assertEquals("System-retained Czech locale","cs",
                    it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
                android.util.Log.i("InstalledCzechFit","landscape=$landscape widthDp=${config.screenWidthDp} heightDp=${config.screenHeightDp} fontScale=${config.fontScale}")
                val fit=it.window.decorView.findViewWithTag<View>("zoom_fit_view")
                assertNotNull("Mounted Fit icon",fit)
                assertEquals("Complete Czech accessibility name",expected,fit.contentDescription.toString())
                val bounds=Rect()
                assertTrue("Full Fit hit target",fit.getLocalVisibleRect(bounds) &&
                    bounds.contains(Rect(0,0,fit.width,fit.height)))
            }
            val button=device.findObject(UiSelector().description(expected))
            assertTrue("Czech Fit is exposed through native accessibility",button.waitForExists(5000))
            assertTrue("Real Fit tap establishes the fitted baseline",button.click())
            instrumentation.waitForIdleSync()
            var fitted=0f
            var beforeTap=0f
            onMain {
                fitted=it.paintCanvas.zoom
                // Set only the viewport precondition. The Fit action happens through
                // the installed view and no test code calls fit() to make it pass.
                it.paintCanvas.zoomAt(fitted*0.5f)
                beforeTap=it.paintCanvas.zoom
                assertTrue("Prepared a visibly different zoom",beforeTap<fitted-.01f)
            }
            assertTrue("Real Fit tap changes the viewport",button.click())
            awaitState("tap restores the fitted viewport") {kotlin.math.abs(it.paintCanvas.zoom-fitted)<.001f}
            onMain {
                assertNotEquals("Fit did not leave the pre-tap viewport unchanged",beforeTap,it.paintCanvas.zoom)
                val bitmap=it.document.bitmap
                val canvas=it.paintCanvas
                val topLeft=canvas.toScreen(0f,0f)
                val bottomRight=canvas.toScreen(bitmap.width.toFloat(),bitmap.height.toFloat())
                assertTrue("Fit brings the entire fixture into the canvas view",
                    topLeft.x>=-.01f && topLeft.y>=-.01f &&
                        bottomRight.x<=canvas.width+.01f && bottomRight.y<=canvas.height+.01f)
                assertEquals(120,bitmap.width);assertEquals(80,bitmap.height)
                val actual=IntArray(pixels.size)
                bitmap.getPixels(actual,0,120,0,0,120,80)
                assertArrayEquals("Fit and rotation preserve all fixture pixels",pixels,actual)
                assertFalse("Fit must not dirty the drawing",it.document.dirty)
            }
            // The fixed corner shortcut and the text command are different surfaces.
            click("tool_ZOOM")
            onMain { editor ->
                val panel=editor.window.decorView.findViewWithTag<TextView>("zoom_fit")
                assertNotNull("Mounted Navigate panel Fit command",panel)
                panel.requestRectangleOnScreen(Rect(0,0,panel.width,panel.height),true)
            }
            instrumentation.waitForIdleSync()
            val tap=IntArray(2)
            onMain { editor ->
                val panel=editor.window.decorView.findViewWithTag<TextView>("zoom_fit")
                val visible=Rect()
                assertTrue("Full panel command is visible",panel.isShown &&
                    panel.getLocalVisibleRect(visible) &&
                    visible.contains(Rect(0,0,panel.width,panel.height)))
                assertEquals("Panel Czech wording",panelExpected,panel.text.toString())
                val layout=requireNotNull(panel.layout)
                assertTrue("Panel caption has a native line layout",layout.lineCount>0)
                val available=panel.height-panel.compoundPaddingTop-panel.compoundPaddingBottom
                val last=layout.lineCount-1
                val textHeight=layout.getLineBottom(last)-layout.getLineTop(0)
                val full=layout.getLineEnd(last)==layout.text.length &&
                    (0..last).none { layout.getEllipsisCount(it)>0 } &&
                    (0..last).all { layout.getLineLeft(it)>=-.5f && layout.getLineRight(it)<=layout.width+.5f } &&
                    textHeight<=available
                val evidence="landscape=$landscape fontScale=$scale lines=${layout.lineCount} textHeight=$textHeight available=$available full=$full"
                android.util.Log.i("InstalledCzechFitPanel",evidence)
                if(!full) clippedProfiles.add(evidence)
                panel.getLocationOnScreen(tap)
                tap[0]+=panel.width/2
                tap[1]+=panel.height/2
            }
            assertTrue("Tap panel Fit to establish its fitted baseline",device.click(tap[0],tap[1]))
            instrumentation.waitForIdleSync()
            onMain {
                fitted=it.paintCanvas.zoom
                it.paintCanvas.zoomAt(fitted*0.5f)
                beforeTap=it.paintCanvas.zoom
                assertTrue("Panel test prepared a distinct zoom",beforeTap<fitted-.01f)
            }
            assertTrue("Tap the visible Czech panel Fit again",device.click(tap[0],tap[1]))
            awaitState("panel Fit restores the fitted viewport") {kotlin.math.abs(it.paintCanvas.zoom-fitted)<.001f}
            onMain {
                val canvas=it.paintCanvas
                val bitmap=it.document.bitmap
                val topLeft=canvas.toScreen(0f,0f)
                val bottomRight=canvas.toScreen(bitmap.width.toFloat(),bitmap.height.toFloat())
                assertTrue("Panel Fit brings the entire image into the viewport",
                    topLeft.x>=-.01f && topLeft.y>=-.01f &&
                        bottomRight.x<=canvas.width+.01f && bottomRight.y<=canvas.height+.01f)
                assertEquals(120,bitmap.width);assertEquals(80,bitmap.height)
                val actual=IntArray(pixels.size)
                bitmap.getPixels(actual,0,120,0,0,120,80)
                assertArrayEquals("Panel Fit preserves all pixels",pixels,actual)
                assertFalse("Panel Fit does not dirty the drawing",it.document.dirty)
            }
            click("navigate_draw")
        }
        var failure: Throwable?=null
        try {
            for(scale in listOf(1f,2f)) {
                font.transitionFontScale(scale)
                awaitState("Czech editor at font scale $scale") {
                    it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                        kotlin.math.abs(it.resources.configuration.fontScale-scale)<.001f
                }
                onMain {
                    it.document.newImage(120,80)
                    it.document.bitmap.setPixels(pixels,0,120,0,0,120,80)
                    it.document.markSaved()
                }
                verifyProfile(false,scale)
                verifyProfile(true,scale)
            }
            assertTrue("Czech panel caption must render in full: ${clippedProfiles.joinToString("; ")}",
                clippedProfiles.isEmpty())
        } catch(error: Throwable) {
            failure=error
        } finally {
            fun cleanup(block: ()->Unit) {
                try {block()} catch(error: Throwable) {
                    val primary=failure
                    if(primary==null) failure=error else primary.addSuppressed(error)
                }
            }
            cleanup {onMain {it.requestedOrientation=originalOrientation}}
            cleanup {font.transitionFontScale(originalFontScale)}
        }
        failure?.let {throw it}
    }


    @Test @SdkSuppress(minSdkVersion=35,maxSdkVersion=35)
    fun bretonPickerShowsAndActivatesBothVisibleFitCommands() {
        chooseAppLanguage("br")
        awaitState("Breton editor ready") {
            it.startupReady && !it.busy && it.window.decorView.hasWindowFocus() &&
                it.resources.configuration.locales[0].toLanguageTag()=="br"
        }
        fun caption(tag: String) = context.createConfigurationContext(
            android.content.res.Configuration().apply {setLocales(LocaleList.forLanguageTags(tag))}
        ).getString(R.string.ui_fit)
        val expected=caption("br")
        assertNotEquals("Breton Fit resource must not fall back to English",caption("en-US"),expected)
        val pixels=IntArray(120*80) {if(it%120 in 20..58 && it/120 in 30..42) Color.BLUE else Color.WHITE}
        onMain {
            assertEquals("Breton picker selection reached Android","br",
                it.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            it.document.newImage(120,80)
            it.document.bitmap.setPixels(pixels,0,120,0,0,120,80)
            it.document.markSaved()
        }
        fun verify(tag: String) {
            onMain {
                val button=requireNotNull(it.window.decorView.findViewWithTag<TextView>(tag))
                button.requestRectangleOnScreen(Rect(0,0,button.width,button.height),true)
            }
            instrumentation.waitForIdleSync()
            val centre=IntArray(2)
            onMain {
                val button=requireNotNull(it.window.decorView.findViewWithTag<TextView>(tag))
                val visible=Rect()
                assertTrue("Entire $tag control is visible",button.isShown &&
                    button.getLocalVisibleRect(visible) &&
                    visible.contains(Rect(0,0,button.width,button.height)))
                assertEquals("Installed caption for $tag",expected,button.text.toString())
                val layout=requireNotNull(button.layout)
                val last=layout.lineCount-1
                assertTrue("No clipped or ellipsized Breton caption on $tag",
                    last>=0 && layout.getLineEnd(last)==layout.text.length &&
                    (0..last).all {line -> layout.getEllipsisCount(line)==0 &&
                        layout.getLineLeft(line)>=-.5f && layout.getLineRight(line)<=layout.width+.5f} &&
                    layout.getLineBottom(last)-layout.getLineTop(0)<=
                        button.height-button.compoundPaddingTop-button.compoundPaddingBottom)
                button.getLocationOnScreen(centre)
                centre[0]+=button.width/2
                centre[1]+=button.height/2
            }
            assertTrue("Native tap establishes fit for $tag",device.click(centre[0],centre[1]))
            instrumentation.waitForIdleSync()
            var fitted=0f
            onMain {
                fitted=it.paintCanvas.zoom
                it.paintCanvas.zoomAt(fitted*0.5f)
                assertTrue("Distinct input zoom for $tag",it.paintCanvas.zoom<fitted-.01f)
            }
            assertTrue("Native tap applies fit for $tag",device.click(centre[0],centre[1]))
            awaitState("Native $tag restores viewport") {kotlin.math.abs(it.paintCanvas.zoom-fitted)<.001f}
            onMain {
                val bitmap=it.document.bitmap
                val canvas=it.paintCanvas
                val topLeft=canvas.toScreen(0f,0f)
                val bottomRight=canvas.toScreen(bitmap.width.toFloat(),bitmap.height.toFloat())
                assertTrue("Entire image fits the viewport for $tag",topLeft.x>=-.01f && topLeft.y>=-.01f &&
                    bottomRight.x<=canvas.width+.01f && bottomRight.y<=canvas.height+.01f)
                assertEquals(120,bitmap.width); assertEquals(80,bitmap.height)
                val actual=IntArray(pixels.size)
                bitmap.getPixels(actual,0,120,0,0,120,80)
                assertArrayEquals("Fit preserves the drawing for $tag",pixels,actual)
                assertFalse("Fit does not dirty the drawing for $tag",it.document.dirty)
                android.util.Log.i("InstalledBretonFit","control=$tag caption=$expected complete=true viewportRestored=true")
            }
        }
        click("tool_ZOOM")
        verify("zoom_fit")
        click("navigate_draw")
        click("menu_Edit")
        click("edit_category_CANVAS")
        click("command_Edit_1")
        verify("trim_fit")
        click("trim_cancel")
    }


}
