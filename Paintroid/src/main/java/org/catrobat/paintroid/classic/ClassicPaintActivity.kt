/* AN Paint additions, 2026-09-07; layout updated 2026-09-08. GNU AGPL-3.0-or-later; no warranty.
 * A drawing workspace in the modified Catrobat/Paintroid distribution.
 */
package org.catrobat.paintroid.classic

import org.catrobat.paintroid.R

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.res.Configuration
import android.text.TextUtils
import org.json.JSONObject
import org.json.JSONArray
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ClassicPaintActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) { super.attachBaseContext(AppLanguage.wrap(base)) }
    companion object {
        const val OPEN_IMAGE = 701
        const val IMPORT_IMAGE = 702
        const val SAVE_IMAGE = 703
        const val EXPORT_SOURCE = 704
        const val ASSEMBLY_IMAGE = 705
        const val EXPORT_RECOVERY = 706
        const val GALLERY_IMAGE = 707
        const val LEGACY_CREDITS = 708
        const val SOURCE_ASSET = "local-source/AN-Paint-source.zip"
    }
    lateinit var document: PaintDocument; private set
    lateinit var paintCanvas: PaintCanvas; private set
    private lateinit var root: LinearLayout
    private lateinit var options: LinearLayout
    private lateinit var titleText: TextView
    private lateinit var statusText: TextView
    private val statusAfterLayout=Runnable {if(!isDestroyed) updateStatus()}
    private var cursorStatusHeight=0
    private lateinit var undoButton: ActionButton
    private lateinit var redoButton: ActionButton
    private lateinit var zoomSlider: SeekBar
    private var syncingZoom = false
    private val toolButtons = linkedMapOf<PaintTool, ToolButton>()
    private val categoryButtons = linkedMapOf<ToolCategory, ToolCategoryButton>()
    private val categoryGroups = linkedMapOf<ToolCategory, View>()
    private val categoryTools = linkedMapOf<ToolCategory, PaintTool>()
    private var expandedCategory: ToolCategory? = null
    private var toolOptionsExpanded = false
    private var activeTab = "View"
    private lateinit var drawingOptionsHost: LinearLayout
    private lateinit var cursorOptionsHost: LinearLayout
    private var cursorOptionsExpanded=false
    private lateinit var navigationOptionsHost: LinearLayout
    private lateinit var viewDetailsHost: View
    private lateinit var toolOptionsView: View
    private lateinit var tabPanelHost: FrameLayout
    private val tabPanels = linkedMapOf<String, View>()
    private val tabButtons = linkedMapOf<String, Button>()
    private lateinit var editDetails: LinearLayout
    private lateinit var editCommands: View
    private var expandedEditGroup: EditGroup?=null
    private lateinit var toolDrawer: ScrollView
    private var portraitColours: View? = null
    private var documentName: DocumentName = DocumentName.Untitled
    private val filename get()=documentName.text()
    private var exportOptions=ExportOptions()
    private var savedTarget: SavedTarget? = null
    private var isExporting = false
    private var shareAfterSave=false
    private lateinit var recentColours: RecentColours
    private val recentCells=mutableListOf<View>()
    private val customPaletteCells=mutableListOf<SavedColourCell>()
    private var fullscreen=false
    private var afterSave: (() -> Unit)? = null
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var startup: EditorStartup<AutosaveStore.Recovery<RecoveredEditor>>
    @Volatile var startupReady=false; private set
    private var startupFailure: String?=null
    private var initialCanvasSized=false
    private val pendingStartupEvents=mutableListOf<Bundle>()
    private var deliveringStartupEvents=false
    @Volatile var busy = false; private set
    private var operationsInFlight = 0
    private var resizeDialog: AlertDialog? = null
    private var importSelection: ImportSelection? = null
    private var pendingImportFile: File? = null
    var lastIoError: String? = null; private set
    private var textSettings=TextSettings()
    private lateinit var sidebar: LinearLayout
    private lateinit var colourStatus: ColourStatusButton
    private lateinit var paletteBar: LinearLayout
    private lateinit var sidebarToggle: ActionButton
    private var sidebarExpanded = true
    private var paletteExpanded = true
    private var drawingTool = PaintTool.PENCIL
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private var imageCreditEditor: GalleryCredits.EditorSession?=null
    private var imageCreditSession: CreditEditSession?=null
    private var unrestoredCreditSessionToken: String?=null
    private var creditSessionRestoreError: AlertDialog?=null
    private var galleryCreditSessionToken: String?=null
    private val adoptedCreditSessions=linkedMapOf<String,CreditEditSession.AdoptionReceipt>()
    private lateinit var autosave: AutosaveStore
    private val autosaveHandler = Handler(Looper.getMainLooper())
    private var draftGeneration = 0L
    @Volatile private var savedDraftGeneration = -1L
    private var failedDraftGeneration = -1L
    private var autosaveError: UiMessage? = null
    val lastAutosaveError get()=autosaveError?.text()
    private var autosaveReady = false
    private var autosaveBlocked = false
    private var recoveryNotice: UiMessage? = null
    private var recoveryExport: File? = null
    private var draftCancellation: AtomicBoolean? = null
    private var autosaving = false
    private var openPrompt: AlertDialog? = null
    private var awaitingOpenResult = false
    private var stopped = false
    private var draftStatus: UiMessage = UiMessage.Resource(R.string.ui_draft_not_saved_yet)
    private val saveDraft = Runnable { saveDraftIfReady() }
    private val surface = EditorColours.surface
    private val ink = EditorColours.onSurface

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLanguage.refresh(this);documentName=DocumentName.Untitled;textSettings=TextSettings()
        autosave=AutosaveStore(filesDir)
        galleryCreditSessionToken=savedInstanceState?.getString("gallery_credit_session")
        // Adoption receipts belong only to this instance's captured document generation.
        // Replaying them onto a recovered older draft could release credits never saved there.
        recentColours=RecentColours(this)
        val prefs=getSharedPreferences("classic-ui",MODE_PRIVATE)
        val firstArrowLayout=!prefs.getBoolean("arrow_layout_initialized",false)
        sidebarExpanded=firstArrowLayout || prefs.getBoolean("sidebar_expanded",true)
        paletteExpanded=firstArrowLayout || prefs.getBoolean("palette_expanded",true)
        prefs.edit().putBoolean("arrow_layout_initialized",true).apply()
        unrestoredCreditSessionToken=savedInstanceState?.getString("main_credit_session")
        savedInstanceState?.let {
            exportOptions=ExportOptions(ImageFormat.values().getOrElse(it.getInt("export_format")) {ImageFormat.PNG},it.getInt("export_quality",95),it.getBoolean("export_lossless",true),it.getBoolean("export_dither",true),it.getBoolean("export_tiff_compressed",true),it.getInt("export_ico_size",256),it.getInt("export_ascii_columns",100),it.getBoolean("export_ascii_invert",false))
            shareAfterSave=it.getBoolean("share_after_save");isExporting=it.getBoolean("is_exporting")
        }
        savedInstanceState?.getParcelableArrayList<Bundle>("startup_events")?.let {pendingStartupEvents.addAll(it)}
        if(savedInstanceState==null && externalImageUri(intent)!=null) enqueueExternalImage(intent)
        showStartup()
        startup=EditorStartup(worker,java.util.concurrent.Executor {runOnUiThread(it)},
            load={recoverEditor(this,autosave)},release={it.value.document.close()},receive=::receiveStartup)
        startup.start()
    }

    private fun showStartup() {
        busy=true
        val loading=LinearLayout(this).apply {
            tag="editor_startup";orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER
            setBackgroundColor(surface)
            if(startupFailure==null) addView(ProgressBar(this@ClassicPaintActivity).apply {tag="editor_startup_progress"})
            addView(FlowTextView(this@ClassicPaintActivity).apply {
                tag="editor_startup_label";columnHeightDp=(resources.configuration.screenHeightDp-160).coerceIn(96,240)
                text=startupFailure ?: ui(R.string.ui_please_wait_for_the_current_operation);contentDescription=text;setTextColor(ink)
                gravity=Gravity.CENTER;setPadding(dp(24),dp(24),dp(24),dp(24))
            })
        }
        setContentView(loading);LocaleTypography.install(loading)
    }

    private fun receiveStartup(result: Result<AutosaveStore.Recovery<RecoveredEditor>>) {
        val recoveredEditor=result.getOrElse {error ->
            // Do not install or autosave an empty canvas after unexpected startup failure.
            lastIoError=error.message ?: ui(R.string.ui_please_try_again)
            startupFailure=ui(R.string.ui_could_not_complete_the_edit,lastIoError!!);showStartup();return
        }
        if(isFinishing || isDestroyed) {worker.execute {recoveredEditor.value.document.close()};return}
        if(!autosave.isCurrent(recoveredEditor)) {
            worker.execute {recoveredEditor.value.document.close()};startup.start();return
        }
        val recovery=recoveredEditor.value
        document=recovery.document
        documentName=recovery.documentName
        textSettings=recovery.textSettings;savedTarget=recovery.savedTarget
        draftStatus=recovery.draftStatus;autosaveBlocked=recovery.autosaveBlocked
        autosaveError=recovery.lastAutosaveError;recoveryNotice=recovery.recoveryNotice
        val recovered=recovery.metadata;val restored=recovery.restored
        initialCanvasSized=restored
        paintCanvas=PaintCanvas(this,document).apply {
            tag="paint_canvas"
            onStatus={ updateStatus(); scheduleAutosave() }
            onCursorDrawingToggled={ drawing ->
                LocaleTypography.showMessage(this@ClassicPaintActivity,ui(if(drawing) R.string.ui_cursor_pan_draw32 else R.string.ui_cursor_pan_move32),Toast.LENGTH_LONG)
            }
            onPick={ colour -> recentColours.add(colour);refreshRecentColours();updateColours();updateStatus();scheduleAutosave() }
            onText={ x,y -> showTextDialog(x,y) }
            onFill={ x,y -> backgroundEdit { document.fill(x,y) } }
            onError={ editFailed(it) }
        }
        recovered?.optJSONObject("canvas")?.let { paintCanvas.restoreDraft(it) }
        expandedCategory=ToolCategory.forTool(paintCanvas.tool)
        expandedCategory?.let {categoryTools[it]=paintCanvas.tool}
        buildWorkspace()
        if (!restored) paintCanvas.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(view: View,l: Int,t: Int,r: Int,b: Int,ol: Int,ot: Int,or: Int,ob: Int) {
                if (r-l <= dp(20)+24 || b-t <= dp(20)+24) return
                view.removeOnLayoutChangeListener(this)
                try {editAction { document.newImage(r-l-dp(20)-24,b-t-dp(20)-24) };paintCanvas.fit()}
                finally {
                    // Removing this listener ends its ownership of initial canvas sizing,
                    // even if allocation failed. Never resize after accepting deferred input.
                    initialCanvasSized=true;deliverPendingInputs()
                }
            }
        })
        document.validateCreditMetadata={credits -> AutosaveStore.metadataBytes(draftMetadata().put("image_credits",credits));Unit}
        document.validatePastedCreditMetadata={credits,width,height ->
            AutosaveStore.metadataBytes(draftMetadata().apply {
                put("image_credits",credits);put("floating_rect",JSONArray(listOf(0f,0f,width.toFloat(),height.toFloat())))
                put("floating_rotation",0.0);remove("selection_outline")
            });Unit
        }
        document.changed={ runOnUiThread { if (!isDestroyed) { paintCanvas.invalidate();updateStatus();scheduleAutosave() } } }
        startupReady=true;busy=false;autosaveReady=true;updateStatus();scheduleAutosave()
        recoveryNotice?.let { notice -> paintCanvas.post { message(notice.text()) } }
        unrestoredCreditSessionToken?.let {token ->
            try {
                val session=CreditEditSession.open(filesDir,token)
                val field=session.draft?.takeIf {value -> document.imageCredits.any {it.source==value.source}}
                if(field!=null) showImageCredits(field,session)
                else unrestoredCreditSessionToken=null
            } catch(_: Exception) {
                creditSessionRestoreError=EditorDialogBuilder(this).setMessage(ui(R.string.gallery_credit_could_not_save))
                    .setPositiveButton(ui(R.string.ui_done),null).show()
            }
        }
        deliverPendingInputs()
    }

    private fun deferStartupInput() = !startupReady || !initialCanvasSized ||
        pendingStartupEvents.isNotEmpty() || deliveringStartupEvents

    private fun enqueueExternalImage(incoming: Intent) {
        pendingStartupEvents.add(Bundle().apply {putString("kind","intent");putParcelable("data",incoming)})
    }

    private fun deliverPendingInputs() {
        if(!startupReady || !initialCanvasSized || isFinishing || isDestroyed || deliveringStartupEvents) return
        // Preserve dispatch order across results/intents and another recreation. Keep a
        // startup backlog until I/O finishes rather than dropping explicit selections.
        deliveringStartupEvents=true
        try {
            while(!busy && pendingStartupEvents.isNotEmpty()) {
                val event=pendingStartupEvents.removeAt(0)
                if(event.getString("kind")=="intent") event.getParcelable<Intent>("data")?.let(::handleExternalImage)
                else handleActivityResult(event.getInt("request"),event.getInt("result"),event.getParcelable("data"))
            }
        } finally {deliveringStartupEvents=false}
    }

    private val panelLimit get() = dp(if (landscape) (resources.configuration.screenHeightDp-96).coerceAtLeast(136) else minOf(256, resources.configuration.screenHeightDp / 3))
    private val sidePanelWidth get() = dp(minOf(248,resources.configuration.screenWidthDp / 3))
    private val toolHeight get() = PanelToolButton.tileSize(this)
    private fun buildWorkspace() {
        paintCanvas.pauseGesture()
        paintCanvas.contentDescription=ui(R.string.ui_drawing_canvas_pinch_and_move_two_fingers_to)
        (paintCanvas.parent as? android.view.ViewGroup)?.removeView(paintCanvas)
        toolButtons.clear();categoryButtons.clear();categoryGroups.clear();recentCells.clear()
        tabPanels.clear();tabButtons.clear();customPaletteCells.clear()
        root=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setBackgroundColor(surface);fitsSystemWindows=true}
        setContentView(root);makeHeader();LocaleTypography.install(root)
        tabPanelHost=FrameLayout(this).apply {tag="tab_panel_host"}
        val sideRibbon=if(landscape) LinearLayout(this).apply {
            orientation=LinearLayout.HORIZONTAL;isBaselineAligned=false;tag="vertical_ribbon_rail";layoutDirection=View.LAYOUT_DIRECTION_LTR
            addView(VerticalUi.detach(root.findViewWithTag<View>("tabs_row")),LinearLayout.LayoutParams(-2,-1))
            addView(tabPanelHost,LinearLayout.LayoutParams(-2,-1))
        } else null
        if(sideRibbon==null) root.addView(tabPanelHost,LinearLayout.LayoutParams(-1,-2))
        sidebar=RibbonPanel(this,panelLimit,landscape).apply {tag="sidebar"}
        val primary=LinearLayout(this).apply {orientation=if(landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;isBaselineAligned=false;tag="primary_tools";layoutDirection=View.LAYOUT_DIRECTION_LTR}
        ToolCategory.values().forEach {category ->
            val entry=ToolCategoryButton(this,category,categoryTools[category] ?: category.tools.first(),!landscape).apply {
                tag="category_${category.name}";setOnClickListener {if(!busy) editAction {toggleCategory(category)}}
                categoryButtons[category]=this
            }
            primary.addView(entry,LinearLayout.LayoutParams(-2,toolHeight))
        }
        listOf(PaintTool.ERASER,PaintTool.FILL,PaintTool.PICKER).forEach {
            primary.addView(makeToolButton(it),LinearLayout.LayoutParams(-2,toolHeight))
        }
        if(landscape) {
            for(i in 0 until primary.childCount) primary.getChildAt(i).layoutParams=LinearLayout.LayoutParams(toolHeight,toolHeight)
            sidebar.addView(ScrollView(this).apply {tag="primary_tool_scroll";addView(primary)},LinearLayout.LayoutParams(toolHeight,-1))
        } else sidebar.addView(HorizontalScrollView(this).apply {tag="primary_tool_scroll";addView(primary)},LinearLayout.LayoutParams(-1,toolHeight))
        val drawerContent=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(4),0,dp(4),dp(4))}
        toolDrawer=LimitedScrollView(this,panelLimit,if(landscape) sidePanelWidth else Int.MAX_VALUE).apply {tag="tool_scroll";addView(drawerContent)}
        ToolCategory.values().forEach {category ->
            val group=LinearLayout(this).apply {isBaselineAligned=false;tag="category_tools_${category.name}"}
            category.tools.forEach {group.addView(makeToolButton(it),LinearLayout.LayoutParams(-2,toolHeight))}
            if(category==ToolCategory.INSERT) group.addView(panelButton(ui(EditorCommand.OTHER_IMAGES.labelId),"insert_other_images",android.R.drawable.ic_menu_gallery) {
                showOtherImages()
            },LinearLayout.LayoutParams(toolHeight,toolHeight))
            val rail: View=if(landscape) {
                // Wrap the category into tiles above its options, beside the primary tool rail.
                val grid=GridLayout(this).apply {columnCount=2;alignmentMode=GridLayout.ALIGN_BOUNDS}
                while(group.childCount>0) grid.addView(VerticalUi.detach(group.getChildAt(0)),GridLayout.LayoutParams().apply {
                    width=toolHeight;height=toolHeight
                })
                group.orientation=LinearLayout.VERTICAL;group.addView(grid)
                HorizontalScrollView(this).apply {addView(group)}
            } else HorizontalScrollView(this).apply {addView(group)}
            categoryGroups[category]=rail;drawerContent.addView(rail)
        }
        options=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="tool_options";setPadding(dp(4),dp(4),dp(4),0)}
        toolOptionsView=if(VerticalText.uiVertical(this@ClassicPaintActivity)) ColumnScrollView(this).apply {addView(options)} else options
        drawingOptionsHost=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;addView(toolOptionsView)}
        drawerContent.addView(drawingOptionsHost)
        sidebar.addView(toolDrawer,LinearLayout.LayoutParams(if(landscape) -2 else -1,if(landscape) -1 else -2))
        tabPanels["Draw"]=if(landscape) sidebar else LimitedScrollView(this,panelLimit).apply {addView(sidebar)}
        fun commands(name: String): View {
            fun control(index: Int,action: PanelCommand): View {
                if(name=="View" && index==0) return makeToolButton(PaintTool.ZOOM)
                val onClick={action.second();refreshCommandPanel(name)}
                return (action.icon?.let {panelButton(action.first,"command_${name}_$index",it,onClick)}
                    ?: button(action.first,"command_${name}_$index",onClick)).apply {
                    isEnabled=menuActionEnabled(action.definition);columnHeightDp=112
                    if(action.definition==EditorCommand.OPEN) {
                        // Opening the picker is read-only, even while a draft owns the pixels.
                        setOnClickListener {if(menuActionEnabled(action.definition)) onClick()}
                    }
                    if(name=="File") {minHeight=dp(56);minimumHeight=dp(56)}
                    if(name=="View" && index==1) {
                        LocaleTooltip.setHelpAction(this) {message(ui(R.string.ui_pixel_grid_help33));true}
                        LocaleTooltip.set(this,ui(R.string.ui_pixel_grid_help33))
                    }
                }
            }
            if(name=="Edit") {
                val panel=LinearLayout(this).apply {orientation=if(landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL;isBaselineAligned=false;tag="edit_commands_panel"}
                val categories=LinearLayout(this).apply {
                    tag="panel_Edit_commands";orientation=if(landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    isBaselineAligned=false;layoutDirection=View.LAYOUT_DIRECTION_LTR
                }
                val groups=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="edit_group_host"}
                val actions=menuActions(name)
                EditGroup.values().forEach {group ->
                    categories.addView(panelButton(ui(group.labelId),"edit_category_${group.name}",group.icon) {
                        expandedEditGroup=if(expandedEditGroup==group) null else group;syncEditGroups()
                    }.apply {disclosure=expandedEditGroup==group;disclosureBeside=landscape},LinearLayout.LayoutParams(toolHeight,toolHeight))
                    val rail=LinearLayout(this).apply {isBaselineAligned=false;layoutDirection=View.LAYOUT_DIRECTION_LTR}
                    group.commands.forEach {definition ->
                        val index=actions.indexOfFirst {it.definition==definition}
                        check(index>=0)
                        rail.addView(control(index,actions[index]),LinearLayout.LayoutParams(toolHeight,toolHeight))
                    }
                    val content: View=if(landscape) {
                        val grid=GridLayout(this).apply {columnCount=2;alignmentMode=GridLayout.ALIGN_BOUNDS}
                        while(rail.childCount>0) grid.addView(VerticalUi.detach(rail.getChildAt(0)),GridLayout.LayoutParams().apply {width=toolHeight;height=toolHeight})
                        HorizontalScrollView(this).apply {addView(grid)}
                    } else HorizontalScrollView(this).apply {addView(rail)}
                    content.tag="edit_group_${group.name}";groups.addView(content)
                }
                val categoryScroll: View=if(landscape) ScrollView(this).apply {addView(categories)} else HorizontalScrollView(this).apply {addView(categories)}
                panel.addView(categoryScroll,LinearLayout.LayoutParams(if(landscape) toolHeight else -1,if(landscape) panelLimit else toolHeight))
                panel.addView(if(landscape) LimitedScrollView(this,panelLimit,sidePanelWidth).apply {addView(groups)} else groups,
                    LinearLayout.LayoutParams(if(landscape) -2 else -1,if(landscape) panelLimit else -2))
                return panel
            }
            if(name=="View") {
                val rail=LinearLayout(this).apply {
                    tag="panel_${name}_commands";isBaselineAligned=false
                    orientation=if(landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                    layoutDirection=View.LAYOUT_DIRECTION_LTR
                }
                menuActions(name).forEachIndexed {index,action ->
                    rail.addView(control(index,action),LinearLayout.LayoutParams(toolHeight,toolHeight))
                }
                return if(landscape) ScrollView(this).apply {addView(rail)} else HorizontalScrollView(this).apply {addView(rail)}
            }
            if(VerticalText.uiVertical(this@ClassicPaintActivity)) {
                val columns=EqualHeightRail(this,landscape).apply {tag="panel_${name}_commands";gravity=Gravity.TOP;layoutDirection=if(VerticalText.uiDirection(this@ClassicPaintActivity)==TextDirection.VERTICAL_RL) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR}
                menuActions(name).forEachIndexed {index,action ->
                    columns.addView(control(index,action),LinearLayout.LayoutParams(-2,-2).apply {setMargins(dp(3),dp(4),dp(3),dp(4))})
                }
                return ColumnScrollView(this).apply {addView(columns)}
            }
            val available=if(landscape) sidePanelWidth else dp(resources.configuration.screenWidthDp)
            val grid=GridLayout(this).apply {columnCount=if(landscape && name=="File") 1 else maxOf(2,available/dp(112));tag="panel_${name}_commands"}
            menuActions(name).forEachIndexed {index,action ->
                grid.addView(control(index,action),GridLayout.LayoutParams().apply {
                    rowSpec=GridLayout.spec(GridLayout.UNDEFINED,GridLayout.FILL)
                    width=available/grid.columnCount-dp(4);height=-2
                    setMargins(dp(2),dp(2),dp(2),dp(2))
                })
            }
            return grid
        }
        listOf("File","Edit","View").forEach {name ->
            val body=LinearLayout(this).apply {orientation=if(name=="View" && landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL;isBaselineAligned=false}
            val grid=commands(name)
            body.addView(grid,LinearLayout.LayoutParams(if(name=="View" && landscape) toolHeight else -1,if(name=="View" && landscape) panelLimit else -2))
            if(name=="Edit") {
                editCommands=grid
                editDetails=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;visibility=View.GONE;tag="edit_details"}
                body.addView(if(VerticalText.uiVertical(this@ClassicPaintActivity)) ColumnScrollView(this).apply {addView(editDetails)} else editDetails)
            }
            if(name=="View") {
                val details=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL}
                navigationOptionsHost=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="navigation_options"}
                details.addView(navigationOptionsHost)
                cursorOptionsHost=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="cursor_options"}
                details.addView(cursorOptionsHost)
                viewDetailsHost=if(landscape) LimitedScrollView(this,panelLimit,sidePanelWidth).apply {addView(details)} else details
                body.addView(viewDetailsHost,LinearLayout.LayoutParams(if(landscape) -2 else -1,if(landscape) panelLimit else -2))
                populateCursorOptions()
            }
            tabPanels[name]=LimitedScrollView(this,panelLimit).apply {tag="panel_$name";addView(body)}
        }
        val colours=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;tag="colour_dock"}
        val colourHeader=LinearLayout(this).apply {isBaselineAligned=false;gravity=Gravity.CENTER_VERTICAL;layoutDirection=View.LAYOUT_DIRECTION_LTR}
        colourStatus=ColourStatusButton(this).apply {
            tag="colour_status";editForeground={if(!busy) colourDialog(false)};editBackground={if(!busy) colourDialog(true)}
        }
        colourHeader.addView(colourStatus,LinearLayout.LayoutParams(dp(132),dp(88)))
        val swapIcon=if(VerticalText.uiVertical(this@ClassicPaintActivity)) R.drawable.classic_swap else R.drawable.classic_swap_vertical
        colourHeader.addView(panelButton(ui(EditorCommand.SWAP_COLOURS.labelId),"swap_colours",swapIcon) {val old=document.foreground;document.foreground=document.background;document.background=old;updateColours()},LinearLayout.LayoutParams(-2,toolHeight))
        colourHeader.addView(panelButton(ui(EditorCommand.RESET_COLOURS.labelId),"reset_colours",R.drawable.classic_bw) {document.foreground=Color.BLACK;document.background=Color.WHITE;updateColours()},LinearLayout.LayoutParams(-2,toolHeight))
        colourHeader.addView(panelButton(ui(EditorCommand.ADVANCED_COLOUR.labelId),"advanced_colour",R.drawable.classic_palette) {colourDialog(false,advanced=true)},LinearLayout.LayoutParams(-2,toolHeight))
        if(landscape) {
            val actions=LinearLayout(this).apply {isBaselineAligned=false}
            while(colourHeader.childCount>1) actions.addView(VerticalUi.detach(colourHeader.getChildAt(1)))
            colourHeader.orientation=LinearLayout.VERTICAL;colourHeader.addView(actions,LinearLayout.LayoutParams(-2,-2))
        }
        colours.addView(HorizontalScrollView(this).apply {addView(colourHeader)})
        makePalette(colours);makeCustomPalette(colours)
        tabPanels["Color"]=LimitedScrollView(this,panelLimit).apply {tag="panel_Color";addView(colours)}
        tabPanels.forEach {(name,panel) ->tabPanelHost.addView(panel,FrameLayout.LayoutParams(if(landscape) {if(name in listOf("Draw","Edit","View")) -2 else sidePanelWidth} else -1,if(landscape && name=="Draw") -1 else -2))}
        val workspace=FrameLayout(this).apply {tag="workspace_overlay";layoutDirection=View.LAYOUT_DIRECTION_LTR}
        val canvasArea=if(sideRibbon==null) workspace else FrameLayout(this)
        if(VerticalText.uiVertical(this@ClassicPaintActivity)) {
            val canvasRow=LinearLayout(this).apply {isBaselineAligned=false;tag="vertical_workspace"}
            statusText=FlowTextView(this).apply {tag="status_text";textSize=11f;columnHeightDp=600;setPadding(dp(4),dp(8),dp(4),dp(8))}
            val statusRail=HorizontalScrollView(this).apply {tag="vertical_status_rail";addView(statusText,android.view.ViewGroup.LayoutParams(-2,-1))}
            canvasRow.addView(statusRail,LinearLayout.LayoutParams(dp(52),-1))
            canvasRow.addView(paintCanvas,LinearLayout.LayoutParams(0,-1,1f))
            canvasArea.addView(canvasRow,FrameLayout.LayoutParams(-1,-1))
        } else canvasArea.addView(paintCanvas,FrameLayout.LayoutParams(-1,-1))
        if(sideRibbon!=null) {
            val split=LinearLayout(this).apply {isBaselineAligned=false;layoutDirection=View.LAYOUT_DIRECTION_LTR}
            split.addView(sideRibbon,LinearLayout.LayoutParams(-2,-1))
            split.addView(canvasArea,LinearLayout.LayoutParams(0,-1,1f))
            workspace.addView(split,FrameLayout.LayoutParams(-1,-1))
        }
        canvasArea.addView(panelButton(ui(R.string.ui_cursor_start31),"cursor_draw_toggle",R.drawable.classic_cursor) {
            paintCanvas.toggleCursorDrawing()
        }.apply {
            LocaleTooltip.setHelpAction(this) {showCursorHelp();true}
        },FrameLayout.LayoutParams(-2,toolHeight,Gravity.BOTTOM or Gravity.END).apply {setMargins(dp(8),dp(8),dp(28),dp(28))})
        root.addView(workspace,LinearLayout.LayoutParams(-1,0,1f))
        makeStatus();populateToolOptions(paintCanvas.tool)
        if(paintCanvas.trim!=null) showBoundsOptions()
        syncPanels();updateColours();updateStatus();syncFullscreen()
    }

    private fun selectTab(name: String) {
        activeTab=name;sidebarExpanded=true;syncPanels()
        if(name=="Color") refreshCustomPalette()
    }
    private fun refreshCommandPanel(name: String) {
        menuActions(name).forEachIndexed {index,action ->
            root.findViewWithTag<Button>("command_${name}_$index")?.let {it.text=action.first;it.contentDescription=action.first;it.isEnabled=menuActionEnabled(action.definition)}
        }
        if(name=="View") syncViewStates()
    }

    private fun syncEditGroups() {
        EditGroup.values().forEach {group ->
            val expanded=expandedEditGroup==group
            root.findViewWithTag<View>("edit_group_${group.name}")?.visibility=if(expanded) View.VISIBLE else View.GONE
            root.findViewWithTag<PanelToolButton>("edit_category_${group.name}")?.let {it.disclosure=expanded;it.isSelected=expanded;it.invalidate()}
        }
        // Collapsing the group also releases its side-panel width.
        root.findViewWithTag<View>("edit_group_host")?.let {host ->
            (if(landscape) host.parent as View else host).visibility=if(expandedEditGroup!=null) View.VISIBLE else View.GONE
        }
    }

    private fun syncViewStates() {
        root.findViewWithTag<PanelToolButton>("command_View_1")?.isSelected=paintCanvas.grid
        root.findViewWithTag<PanelToolButton>("command_View_2")?.isSelected=paintCanvas.cursorMode
        root.findViewWithTag<Button>("cursor_mode_enabled")?.let {
            it.text=ui(if(paintCanvas.cursorMode) R.string.ui_disable_cursor_drawing33 else R.string.ui_enable_cursor_drawing)
            it.contentDescription=it.text;it.isSelected=paintCanvas.cursorMode
        }
    }

    private fun makeToolButton(tool: PaintTool)=ToolButton(this,tool).apply {
        tag="tool_${tool.name}"
        setOnClickListener {if(!busy) editAction {chooseTool(tool)}}
        LocaleTooltip.setHelpAction(this) {message(tool.label+": "+tool.hint);true}
        toolButtons[tool]=this
    }

    private fun toggleCategory(category: ToolCategory) {
        if(expandedCategory==category) {
            // Opening options is a view change: keep unfinished geometry intact.
            toolOptionsExpanded=!toolOptionsExpanded;syncPanels()
        } else {
            chooseTool(categoryTools[category] ?: category.tools.first())
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig);AppLanguage.refresh(this,newConfig)
        if(startupReady) buildWorkspace() else showStartup()
    }

    private fun syncPanels() {
        syncEditGroups();syncViewStates()
        val visible=sidebarExpanded && !fullscreen
        tabPanelHost.visibility=if(visible) View.VISIBLE else View.GONE
        tabPanels.forEach {(name,panel) ->panel.visibility=if(name==activeTab) View.VISIBLE else View.GONE}
        tabButtons.forEach {(name,view) ->view.isSelected=name==activeTab}
        val navigating=paintCanvas.tool==PaintTool.ZOOM
        val host=if(navigating) navigationOptionsHost else drawingOptionsHost
        if(toolOptionsView.parent!==host) host.addView(VerticalUi.detach(toolOptionsView))
        navigationOptionsHost.visibility=if(navigating && toolOptionsExpanded && !cursorOptionsExpanded) View.VISIBLE else View.GONE
        cursorOptionsHost.visibility=if(cursorOptionsExpanded) View.VISIBLE else View.GONE
        viewDetailsHost.visibility=if(navigationOptionsHost.visibility==View.VISIBLE || cursorOptionsHost.visibility==View.VISIBLE) View.VISIBLE else View.GONE
        root.findViewWithTag<PanelToolButton>("command_View_2")?.let {
            it.disclosure=cursorOptionsExpanded;it.disclosureBeside=landscape;it.isSelected=paintCanvas.cursorMode
        }
        toolDrawer.visibility=if(toolOptionsExpanded && !navigating) View.VISIBLE else View.GONE
        categoryGroups.forEach {(category,view) ->view.visibility=if(category==expandedCategory) View.VISIBLE else View.GONE}
        categoryButtons.forEach {(category,view) ->
            view.selectedTool=categoryTools[category] ?: category.tools.first()
            view.expanded=toolOptionsExpanded && expandedCategory==category
            view.isSelected=paintCanvas.tool in category.tools;view.refresh()
        }
        sidebarToggle.isSelected=sidebarExpanded
        sidebarToggle.contentDescription=if(sidebarExpanded) ui(R.string.ui_collapse_toolbox) else ui(R.string.ui_expand_toolbox)
        getSharedPreferences("classic-ui",MODE_PRIVATE).edit().putBoolean("sidebar_expanded",sidebarExpanded).apply()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    private fun label(value: String, size: Float = 13f) = FlowTextView(this).apply {
        text = value; textSize = size; setTextColor(ink); gravity = Gravity.CENTER_VERTICAL
    }
    private fun button(value: String, tagName: String, action: () -> Unit) = FlowButton(this).apply {
        text = value; tag = tagName; contentDescription = value
        isAllCaps = false; textSize = 13f; minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(8), dp(6), dp(8), dp(6))
        setOnClickListener { if (!busy) editAction(action) else message(ui(R.string.ui_please_wait_for_the_current_operation)) }
    }

    private fun panelButton(value: String,tagName: String,icon: Int,action: () -> Unit)=PanelToolButton(this).apply {
        text=value;contentDescription=value;tag=tagName;labelledIcon(icon)
        LocaleTooltip.set(this,value)
        setOnClickListener {if(!busy) editAction(action) else message(ui(R.string.ui_please_wait_for_the_current_operation))}
    }

    private fun actionIcon(icon: EditIcon, tagName: String, action: () -> Unit) = ActionButton(this, icon).apply {
        tag = tagName
        setOnClickListener { if (!busy) editAction(action) }
        LocaleTooltip.setHelpAction(this) { LocaleTypography.showMessage(this@ClassicPaintActivity, icon.label, Toast.LENGTH_SHORT); true }
    }

    private fun makeHeader() {
        titleText=TextView(this).apply {
            text=filename;textSize=13f;tag="document_title";setTextColor(EditorColours.onPrimaryContainer)
            ellipsize=TextUtils.TruncateAt.END;maxLines=1
        }
        val heading=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_VERTICAL;tag="document_heading";setPadding(dp(8),0,dp(4),0)
            addView(titleText,LinearLayout.LayoutParams(-1,-2))
            addView(TextView(this@ClassicPaintActivity).apply {
                text="AN Paint";textSize=10f;tag="document_subtitle";setTextColor(EditorColours.onPrimaryContainer);maxLines=1
            },LinearLayout.LayoutParams(-1,-2))
        }
        val bar=LinearLayout(this).apply {tag="header_bar";gravity=Gravity.CENTER_VERTICAL;layoutDirection=View.LAYOUT_DIRECTION_LTR;setBackgroundColor(EditorColours.primaryContainer)}
        bar.addView(heading,LinearLayout.LayoutParams(0,dp(52),1f))
        val quick=LinearLayout(this).apply {isBaselineAligned=false;gravity=Gravity.CENTER_VERTICAL;tag="quick_actions";layoutDirection=View.LAYOUT_DIRECTION_LTR}
        undoButton=actionIcon(EditIcon.UNDO,"undo") {undoEdit()}
        redoButton=actionIcon(EditIcon.REDO,"redo") {redoEdit()}
        listOf(undoButton,redoButton,
            actionIcon(EditIcon.CUT,"clipboard_cut") {cutSelection()},
            actionIcon(EditIcon.COPY,"clipboard_copy") {copySelection()},
            actionIcon(EditIcon.PASTE,"clipboard_paste") {pasteSelection()},
            actionIcon(EditIcon.SAVE,"save_image") {requestSave(false)}).forEach {quick.addView(it,LinearLayout.LayoutParams(dp(44),dp(44)))}
        bar.addView(quick,LinearLayout.LayoutParams(-2,dp(44)))
        root.addView(bar,LinearLayout.LayoutParams(-1,dp(52)))
        val tabs=LinearLayout(this).apply {orientation=if(landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL;isBaselineAligned=false;tag="tabs_row";gravity=Gravity.TOP;layoutDirection=View.LAYOUT_DIRECTION_LTR}
        val row=TabStrip(this,landscape).apply {tag="tab_strip"}
        listOf("View","Draw","File","Edit","Color").forEach {name ->
            val item=RibbonTab(this,landscape).apply {text=menuTitle(name);contentDescription=text;tag="menu_$name";setOnClickListener {selectTab(name)}}
            tabButtons[name]=item
            row.addView(item,LinearLayout.LayoutParams(if(landscape) -1 else -2,-2))
        }
        if(landscape) tabs.addView(ScrollView(this).apply {tag="menu_bar";addView(row)},LinearLayout.LayoutParams(dp(if(VerticalText.uiVertical(this@ClassicPaintActivity)) 76 else 84),0,1f))
        else tabs.addView(HorizontalScrollView(this).apply {tag="menu_bar";addView(row)},LinearLayout.LayoutParams(0,-2,1f))
        sidebarToggle=actionIcon(EditIcon.SIDEBAR,"sidebar_toggle") {sidebarExpanded=!sidebarExpanded;syncPanels()}.apply {sideLayout=landscape}
        tabs.addView(sidebarToggle,LinearLayout.LayoutParams(dp(44),dp(44)).apply {gravity=Gravity.END})
        root.addView(tabs,LinearLayout.LayoutParams(if(landscape) -2 else -1,if(landscape) 0 else -2))
    }

    private fun makePalette(editor: LinearLayout) {
        val row = LinearLayout(this).apply { tag="palette_bar"; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(2), dp(4), dp(2)) }; paletteBar=row
        val scroll = HorizontalScrollView(this).apply { contentDescription = ui(R.string.ui_colour_palette_tap_for_foreground_hold_for_background) }
        val palette = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val colours = arrayOf(
            "000000", "808080", "800000", "808000", "008000", "008080", "000080", "800080", "808040", "004040", "0080FF", "004080", "8000FF", "804000",
            "FFFFFF", "C0C0C0", "FF0000", "FFFF00", "00FF00", "00FFFF", "0000FF", "FF00FF", "FFFF80", "00FF80", "80FFFF", "8080FF", "FF0080", "FF8040"
        )
        colours.toList().chunked(14).forEach { values ->
            val strip = LinearLayout(this)
            values.forEach { hex ->
                val colour = Color.parseColor("#$hex")
                val swatch = View(this).apply {
                    tag = "colour_$hex"; contentDescription = ui(R.string.ui_colour_tap_foreground_hold_background, hex)
                    isFocusable = true
                    background = GradientDrawable().apply { setColor(colour); setStroke(dp(2), EditorColours.outline) }
                    setOnClickListener { if (!busy) setColour(colour,false) }
                    setOnLongClickListener { if (!busy) setColour(colour,true); true }
                }
                strip.addView(swatch, LinearLayout.LayoutParams(dp(36), dp(36)).apply { setMargins(dp(1), dp(1), dp(1), dp(1)) })
            }
            palette.addView(strip)
        }
        scroll.addView(palette); row.addView(scroll, LinearLayout.LayoutParams(0, dp(76), 1f))
        // Four extra cells stay at the far right, after the scrolling standard colours.
        val recent=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;tag="recent_colours" }
        repeat(2) { rowIndex ->
            val pair=LinearLayout(this)
            repeat(2) { column ->
                val index=rowIndex*2+column
                val cell=View(this).apply {
                    tag="recent_colour_$index";isFocusable=true
                    setOnClickListener { recentColours.colours.getOrNull(index)?.let { if(!busy) setColour(it,false) } }
                    setOnLongClickListener { recentColours.colours.getOrNull(index)?.let { if(!busy) setColour(it,true) };true }
                }
                recentCells.add(cell);pair.addView(cell,LinearLayout.LayoutParams(dp(32),dp(36)).apply {setMargins(dp(1),dp(1),dp(1),dp(1))})
            };recent.addView(pair)
        }
        row.addView(recent);refreshRecentColours()
        editor.addView(row,LinearLayout.LayoutParams(-1,dp(88)))
    }

    private fun makeStatus() {
        cursorStatusHeight=0
        val vertical=VerticalText.uiVertical(this@ClassicPaintActivity)
        val row = (if(vertical) LinearLayout(this) else ZoomStatusLayout(this)).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(7), 0, dp(3), 0); tag="status_bar"
            layoutDirection=View.LAYOUT_DIRECTION_LTR
        }
        if(!VerticalText.uiVertical(this@ClassicPaintActivity)) {
            statusText = TextView(this).apply {
                tag="status_text";text=ui(R.string.ui_ready);textSize=11f
                setTextColor(ink);gravity=Gravity.CENTER_VERTICAL;maxLines=Int.MAX_VALUE
            }
        } else row.gravity=Gravity.END
        val zoomRow = LinearLayout(this).apply {isBaselineAligned=false; gravity = Gravity.CENTER_VERTICAL; tag = "zoom_controls" }
        zoomRow.addView(actionIcon(EditIcon.MINUS, "zoom_out") { paintCanvas.zoomStep(1/1.5f) }, LinearLayout.LayoutParams(dp(40), dp(44)))
        zoomSlider = ZoomSeekBar(this).apply {
            tag = "zoom_slider"; contentDescription = ui(R.string.ui_canvas_zoom); max = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser && !syncingZoom && !busy) paintCanvas.zoomAt(paintCanvas.zoomForSlider(value))
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        zoomRow.addView(zoomSlider, LinearLayout.LayoutParams(dp(108), dp(44)))
        zoomRow.addView(actionIcon(EditIcon.PLUS, "zoom_in") { paintCanvas.zoomStep(1.5f) }, LinearLayout.LayoutParams(dp(40), dp(44)))
        val fit=actionIcon(EditIcon.FIT,"zoom_fit_view") {paintCanvas.fit()}
        fit.contentDescription=ui(R.string.ui_fit_entire_canvas_in_view)
        LocaleTooltip.set(fit,fit.contentDescription.toString())
        zoomRow.addView(fit,LinearLayout.LayoutParams(dp(44),dp(44)))
        if(row is ZoomStatusLayout) row.bind(statusText,zoomRow) else row.addView(zoomRow)
        root.addView(row)
    }

    private fun updateStatus() {
        if (!::statusText.isInitialized) return
        // Canvas sizing can call fit()/onStatus while the status sibling is
        // measured but not yet laid out. setText then clears its native Layout;
        // finishing that same traversal can consume the new layout request.
        // Coalesce geometry-triggered refreshes after the traversal instead.
        root.removeCallbacks(statusAfterLayout)
        if(root.isInLayout) {root.post(statusAfterLayout);return}
        root.findViewWithTag<PanelToolButton>("cursor_draw_toggle")?.let {
            it.visibility=if(paintCanvas.cursorAvailable) View.VISIBLE else View.GONE
            it.text=ui(if(paintCanvas.cursorDrawing) R.string.ui_cursor_stop31 else R.string.ui_cursor_start31)
            it.isEnabled=!busy;it.isSelected=paintCanvas.cursorDrawing;it.contentDescription=it.text
            LocaleTooltip.set(it,it.text)
        }
        root.findViewWithTag<PanelToolButton>("command_View_2")?.isSelected=paintCanvas.cursorMode
        val normalStatus=ui(R.string.ui_px, paintCanvas.tool.label, paintCanvas.zoomStatusLabel(), document.bitmap.width, document.bitmap.height, draftStatus.text())
        val shownStatus=if(busy) (if(autosaving) ui(R.string.ui_autosaving_draft) else ui(R.string.ui_working)) else normalStatus
        if(!VerticalText.uiVertical(this@ClassicPaintActivity) &&
            (root.findViewWithTag<View>("status_bar") as? ZoomStatusLayout)?.isStatusScrollable!=true) {
            statusText.maxLines=if(paintCanvas.cursorMode) Int.MAX_VALUE else 2
            if(paintCanvas.cursorMode) {
                val available=if(statusText.width>0) statusText.width-statusText.compoundPaddingLeft-statusText.compoundPaddingRight
                    else dp((resources.configuration.screenWidthDp-242).coerceAtLeast(32))
                @Suppress("DEPRECATION")
                fun textHeight(value: String)=android.text.StaticLayout(value,statusText.paint,available.coerceAtLeast(1),
                    android.text.Layout.Alignment.ALIGN_NORMAL,statusText.lineSpacingMultiplier,statusText.lineSpacingExtra,statusText.includeFontPadding).height
                // Busy/saved messages must not shrink this area and resize the
                // canvas repeatedly while autosave records its viewport.
                cursorStatusHeight=maxOf(cursorStatusHeight,dp(44),maxOf(textHeight(normalStatus),textHeight(shownStatus))+statusText.compoundPaddingTop+statusText.compoundPaddingBottom)
            } else cursorStatusHeight=0
            val height=if(paintCanvas.cursorMode) cursorStatusHeight else dp(44)
            if(statusText.layoutParams.height!=height) statusText.layoutParams=statusText.layoutParams.apply {this.height=height}
        }
        statusText.text = (if(VerticalText.uiVertical(this@ClassicPaintActivity)) filename+"\n" else "") + shownStatus
        if (::zoomSlider.isInitialized) {
            syncingZoom = true; zoomSlider.progress = paintCanvas.sliderForZoom(); syncingZoom = false
            zoomSlider.isEnabled = !busy
            zoomSlider.contentDescription = ui(R.string.ui_canvas_zoom_771f84, paintCanvas.zoomLabel())
        }
        if (::options.isInitialized) options.findViewWithTag<TextView>("selection_dimensions")?.text=document.selection?.let {
            ui(R.string.ui_0f_0f_px_1f,it.rect.width(),it.rect.height(),it.rotation)
        } ?: ui(R.string.ui_select_an_area)
        if (::options.isInitialized) root.findViewWithTag<TextView>("trim_dimensions")?.text = paintCanvas.trim?.rect?.let { ui(R.string.ui_px_724eb3, it.width(), it.height()) } ?: ""
        if (::editDetails.isInitialized && paintCanvas.trim==null) {editDetails.visibility=View.GONE;editCommands.visibility=View.VISIBLE}
        titleText.text = "$filename${if (document.dirty) " *" else ""}"
        // Pending geometry can be cancelled; an empty history alone cannot be undone.
        redoButton.isEnabled = !busy && document.canRedo
        undoButton.isEnabled = !busy && (document.canUndo || paintCanvas.hasPendingEdit)
        toolButtons.forEach { (tool, view) -> view.isSelected = tool == paintCanvas.tool; view.invalidate() }
        categoryButtons.forEach {(category,view) ->view.isSelected=paintCanvas.tool in category.tools;view.invalidate()}
        listOf("File","Edit","View").forEach {refreshCommandPanel(it)}
    }

    private fun updateColours(persist: Boolean=true) {
        colourStatus.foreground=document.foreground;colourStatus.backgroundColour=document.background;colourStatus.refresh()
        paintCanvas.invalidate();if(persist) scheduleAutosave()
    }

    private fun chooseTool(tool: PaintTool) {
        activeTab=if(tool==PaintTool.ZOOM) "View" else "Draw";sidebarExpanded=true
        if(tool==PaintTool.ZOOM) cursorOptionsExpanded=false
        paintCanvas.selectTool(tool)
        showToolOptions(tool)
    }

    private fun showToolOptions(tool: PaintTool) {
        if(tool!=PaintTool.ZOOM) drawingTool=tool
        expandedCategory=ToolCategory.forTool(tool)
        expandedCategory?.let {categoryTools[it]=tool}
        toolOptionsExpanded=true
        populateToolOptions(tool);syncPanels()
        toolDrawer.scrollTo(0,0)
    }

    private fun populateToolOptions(tool: PaintTool) {
        options.removeAllViews()
        options.addView(label(tool.label, 12f).apply { typeface = Typeface.DEFAULT_BOLD })
        when (tool) {
            PaintTool.SELECT, PaintTool.LASSO -> {
                options.addView(label(ui(R.string.ui_corners_and_edges_resize_round_handle_rotates),11f))
                options.addView(label("").apply { tag="selection_dimensions" })
                options.addView(button(ui(R.string.ui_fit_selection34),"selection_fit_canvas") {
                    if(document.fitSelectionToCanvas()) paintCanvas.fit()
                })
                options.addView(button(ui(R.string.ui_original_size34),"selection_original_size") {
                    if(document.restoreSelectionSize()) paintCanvas.fit()
                })
                options.addView(CheckBox(this).apply {
                    tag="selection_lock_aspect";text=ui(R.string.ui_lock_proportions);textSize=11f;isChecked=paintCanvas.lockSelectionAspect
                    setOnCheckedChangeListener { _,checked -> paintCanvas.lockSelectionAspect=checked;scheduleAutosave() }
                },LinearLayout.LayoutParams(-1,dp(48)))

            }
            PaintTool.FILL -> addSlider(ui(R.string.ui_tolerance), document.tolerance.toInt(), 100) { document.tolerance = it.toFloat() }
            PaintTool.ZOOM -> {
                options.addView(label(ui(R.string.ui_pinch_to_zoom_drag_to_pan),12f))
                options.addView(button(ui(R.string.ui_draw_again), "navigate_draw") { chooseTool(drawingTool) },LinearLayout.LayoutParams(-1,dp(48)))
                options.addView(button(ui(R.string.ui_100), "zoom_actual") { paintCanvas.zoomAt(1f) },LinearLayout.LayoutParams(-1,dp(44)))
                val fit = button(ui(R.string.ui_fit), "zoom_fit") { paintCanvas.fit() }
                // Keep the vertical-script sizing. Horizontal labels may wrap at large text sizes.
                val fitHeight = if (VerticalText.uiVertical(this)) dp(44) else {
                    fit.minHeight = dp(44)
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                }
                options.addView(fit, LinearLayout.LayoutParams(-1, fitHeight))
            }
            PaintTool.PENCIL -> addSlider(ui(R.string.ui_size_px),paintCanvas.pencilSize.toInt(),100,1,"pencil_size") {paintCanvas.pencilSize=it.toFloat()}
            PaintTool.TEXT -> options.addView(label(ui(R.string.ui_tap_canvas_to_type), 12f))
            PaintTool.PICKER -> options.addView(label(ui(R.string.ui_tap_a_pixel), 12f))
            else -> {
                addSlider(ui(R.string.ui_size_px), document.strokeWidth.toInt(), 100, 1, "brush_size") { document.strokeWidth = it.toFloat() }
                if (tool == PaintTool.ROUND_RECT) addSlider(ui(R.string.ui_radius_px),document.cornerRadius.toInt(),
                    maxOf(64,minOf(document.bitmap.width,document.bitmap.height)/2,document.cornerRadius.toInt()),tagName="corner_radius") {
                    document.cornerRadius=it.toFloat();paintCanvas.invalidate()
                }
                if (tool == PaintTool.WATERCOLOR) addSlider(ui(R.string.ui_strength),document.watercolorStrength,100,1,"watercolor_strength") { document.watercolorStrength=it }
                if (tool == PaintTool.SPRAY) addSlider(ui(R.string.ui_spray_radius_px),document.sprayRadius.toInt(),100,1,"spray_radius") { document.sprayRadius=it.toFloat() }
                if (tool in listOf(PaintTool.BRUSH,PaintTool.WATERCOLOR,PaintTool.ERASER,PaintTool.LINE)) {
                    val tips=if(tool==PaintTool.BRUSH) listOf(ui(R.string.ui_round),ui(R.string.ui_square),ui(R.string.ui_calligraphy)) else listOf(ui(R.string.ui_round),ui(R.string.ui_square))
                    addChoice(tips,document.brushTip.coerceIn(tips.indices)) {document.brushTip=it}
                }
                if (tool in listOf(PaintTool.RECTANGLE, PaintTool.POLYGON, PaintTool.ELLIPSE, PaintTool.ROUND_RECT,PaintTool.HEART,PaintTool.STAR,PaintTool.ARROW))
                    addChoice(listOf(ui(R.string.ui_outline), ui(R.string.ui_solid_fill), ui(R.string.ui_fill_line)), document.shapeStyle) { document.shapeStyle = it; paintCanvas.invalidate() }
            }
        }
        if (tool in listOf(PaintTool.POLYGON, PaintTool.CURVE, PaintTool.SELECT, PaintTool.LASSO)) {
            options.addView(button(when (tool) { PaintTool.POLYGON -> ui(R.string.ui_finish_polygon); PaintTool.CURVE -> ui(R.string.ui_finish_curve); else -> ui(R.string.ui_commit_selection) }, "apply") {
                paintCanvas.applyPending()
            }, LinearLayout.LayoutParams(-1, dp(48)))
        }
        if(tool==PaintTool.POLYGON) options.addView(CheckBox(this).apply {
            tag="polygon_close";text=ui(R.string.ui_close_polygon);textSize=11f;isChecked=paintCanvas.closePolygon
            setOnCheckedChangeListener {_,checked -> paintCanvas.closePolygon=checked;paintCanvas.invalidate();scheduleAutosave()}
        })
        options.addView(button(ui(R.string.ui_how_to_use), "tool_help") {
            message(if(paintCanvas.cursorMode && tool in listOf(PaintTool.PENCIL,PaintTool.BRUSH,PaintTool.WATERCOLOR,PaintTool.ERASER)) ui(R.string.ui_cursor_help29) else tool.hint)
        }, LinearLayout.LayoutParams(-1, dp(48)))
        if(tool in listOf(PaintTool.PENCIL,PaintTool.BRUSH,PaintTool.WATERCOLOR,PaintTool.SPRAY,PaintTool.ERASER,PaintTool.LINE,PaintTool.CURVE)) {
            options.addView(button(ui(R.string.ui_drawing_settings),"drawing_settings") {showDrawingSettings(false)},LinearLayout.LayoutParams(-1,dp(48)))
        }
        if(VerticalText.uiVertical(this@ClassicPaintActivity)) VerticalUi.panel(options)
        updateStatus()
    }

    private fun addSlider(name: String, value: Int, maximum: Int, minimum: Int = 0, tagName: String? = null, action: (Int) -> Unit) {
        val control=NumericSlider(this,name,value,minimum,maximum) { action(it);paintCanvas.invalidate();scheduleAutosave() }
        control.slider.tag=tagName
        control.number.tag=tagName?.let { "${it}_value" }
        options.addView(control)
    }

    private fun addChoice(values: List<String>, selected: Int, action: (Int) -> Unit) {
        val choice = button(values[selected], "tool_option") {}
        choice.setOnClickListener {
            EditorDialogBuilder(this).setTitle(ui(R.string.ui_tool_option)).setSingleChoiceItems(values.toTypedArray(), selected) { dialog, which ->
                action(which); choice.text = values[which]; dialog.dismiss()
            }.setNegativeButton(ui(R.string.ui_cancel), null).show()
        }
        options.addView(choice, LinearLayout.LayoutParams(-1, dp(48)))
    }

    private fun menuTitle(name: String)=EditorTab.title(name)
    private data class PanelCommand(val definition: EditorCommand,val second: () -> Unit) {
        val first get()=ui(definition.labelId)
        val icon get()=definition.icon
    }
    private fun command(definition: EditorCommand,action: () -> Unit)=PanelCommand(definition,action)
    private fun menuActions(name: String): List<PanelCommand> = when(name) {
        "File"->(listOf<Pair<EditorCommand,()->Unit>>(
            EditorCommand.NEW to {confirmReplacement {dimensionsDialog(false,true)}},
            EditorCommand.OPEN to {confirmReplacement(openingFile=true) {launchOpen(false)}},
            EditorCommand.SAVE to {requestSave(false)},
            EditorCommand.SAVE_AS to {showSaveOptions(savedTarget?.options?.format ?: ImageFormat.PNG)},
            EditorCommand.EXPORT to {showSaveOptions(exportOptions.format,export=true)},
            EditorCommand.SHARE to {showSaveOptions(exportOptions.format,true,export=true)},
            EditorCommand.ASSEMBLY to {openAssembly()},
            EditorCommand.HELP to {showHelp()},
            EditorCommand.ABOUT to {showAboutOptions()}
        ) + if(autosaveBlocked || autosave.recoveryCopies().isNotEmpty()) listOf(EditorCommand.RECOVERY_COPY to {requestRecoveryExport()}) else emptyList()).map {PanelCommand(it.first,it.second)}
        "Edit"->listOf(
            command(EditorCommand.SELECT_ALL) {selectAll();selectTab("Edit")},
            command(EditorCommand.CANVAS_BOUNDS) {trimCanvas()},
            command(EditorCommand.DELETE_SELECTION) {if(!document.deleteSelection()) message(ui(R.string.ui_select_an_area_first))},
            command(EditorCommand.CANVAS_SIZE) {dimensionsDialog(false,false)},
            command(EditorCommand.CROP_SELECTION) {if(document.cropSelection()) paintCanvas.fit() else message(ui(R.string.ui_select_an_area_first))},
            command(EditorCommand.RESIZE) {dimensionsDialog(true,false)},
            command(EditorCommand.FLIP_HORIZONTAL) {paintCanvas.applyPending();document.transform(Matrix().apply {setScale(-1f,1f)})},
            command(EditorCommand.FLIP_VERTICAL) {paintCanvas.applyPending();document.transform(Matrix().apply {setScale(1f,-1f)})},
            command(EditorCommand.ROTATE_90) {paintCanvas.applyPending();document.transform(Matrix().apply {setRotate(90f)});paintCanvas.fit()},
            command(EditorCommand.ROTATE_180) {paintCanvas.applyPending();document.transform(Matrix().apply {setRotate(180f)})},
            command(EditorCommand.INVERT) {paintCanvas.applyPending();document.invert()},
            command(EditorCommand.CLEAR) {paintCanvas.applyPending();document.clear()}
        )
        "View"->listOf(
            command(EditorCommand.NAVIGATE) {chooseTool(PaintTool.ZOOM)},
            command(EditorCommand.PIXEL_GRID) {paintCanvas.grid=!paintCanvas.grid;paintCanvas.invalidate()},
            command(EditorCommand.CURSOR) {
                cursorOptionsExpanded=!cursorOptionsExpanded
                if(cursorOptionsExpanded) {paintCanvas.setCursorDrawing(false);populateCursorOptions()}
                syncPanels()
            },
            command(EditorCommand.MAGNIFIER) {showDrawingSettings(true)},
            command(EditorCommand.LANGUAGES) {AppLanguage.showPicker(this) {buildWorkspace()}},
            command(EditorCommand.FULLSCREEN) {fullscreen=!fullscreen;syncFullscreen()},
            command(EditorCommand.VIEW_HELP) {message(ui(R.string.ui_pixel_grid_help33))}
        )
        else->emptyList()
    }
    private fun menuActionEnabled(command: EditorCommand) =
        if(command==EditorCommand.OPEN) !awaitingOpenResult && openPrompt==null &&
            (!busy || (autosaving && operationsInFlight==1))
        else !busy
    private fun showAboutOptions() {
        val actions=listOf(
            ui(R.string.ui_about_copyright_licence) to {LegalInfo.showAbout(this)},
            ui(R.string.ui_gnu_agpl_licence) to {LegalInfo.showAsset(this,ui(R.string.ui_gnu_affero_general_public_license),"legal/AGPL-3.0.txt")},
            ui(R.string.ui_third_party_notices) to {LegalInfo.showAsset(this,ui(R.string.ui_open_source_credits_and_notices),"legal/THIRD_PARTY_NOTICES.txt")},
            ui(R.string.ui_export_this_version_s_source_code) to {exportSource()},
            ui(R.string.ui_icons_fonts_artwork_credits) to {LegalInfo.showAsset(this,ui(R.string.ui_icons_fonts_artwork_credits),"legal/ASSET_CREDITS.txt")},
            ui(R.string.ui_gimp_translations31) to {LegalInfo.showAsset(this,ui(R.string.ui_gimp_translations31),"legal/GIMP_TRANSLATION_NOTICES.txt")},
            ui(R.string.ui_image_credits) to {showImageCredits()},
            ui(R.string.ui_image_codec_licences) to {LegalInfo.showCodecLicences(this)},
            ui(R.string.ui_font_licences) to {LegalInfo.showAsset(this,ui(R.string.ui_font_licences),"legal/FONT_NOTICES.txt")},
            ui(R.string.ui_icon_licences) to {LegalInfo.showAsset(this,ui(R.string.ui_icon_licences_kde_breeze),"legal/ICON_NOTICES.txt")}) +
            if(ImageCreditArchive.hasRecords(this)) listOf(ui(R.string.legacy_credits_title) to {showLegacyImageCredits()})
            else emptyList()
        EditorDialogBuilder(this).setScrollableTitle(ui(R.string.ui_about_credits23)).setItems(actions.map {it.first}.toTypedArray()) {_,index->actions[index].second()}
            .setNegativeButton(ui(R.string.ui_done),null).show()
    }

    private fun showOtherImages() {
        val sources=listOf(ui(R.string.ui_from_device34))+IllustrationSource.values().map {it.label}
        EditorDialogBuilder(this).setTitle(ui(EditorCommand.OTHER_IMAGES.labelId)).setItems(sources.toTypedArray()) {_,index ->
            if(index==0) launchOpen(true)
            else try {
                paintCanvas.pauseGesture()
                val session=CreditEditSession.create(filesDir,document.imageCredits,creditEditContext())
                galleryCreditSessionToken=session.token
                startActivityForResult(Intent(this,MediaGalleryActivity::class.java)
                    .putExtra("gallery_provider",IllustrationSource.values()[index-1].name)
                    .putExtra("gallery_canvas_width",document.bitmap.width)
                    .putExtra("gallery_resident_pixels",document.residentPixels)
                    .putExtra(CreditEditSession.EXTRA_SESSION,session.token),GALLERY_IMAGE)
            } catch(_: Exception) {message(ui(R.string.gallery_credit_could_not_save))}
        }.setNegativeButton(ui(R.string.ui_cancel),null).show()
    }

    private fun selectAfterPaste() {
        // Switching to selection before pasting avoids committing a new floating image.
        updateStatus(); paintCanvas.invalidate()
    }

    private fun cutSelection() { if (!document.cutSelection()) message(ui(R.string.ui_select_an_area_first)) }
    private fun copySelection() { if (!document.copySelection()) message(ui(R.string.ui_select_an_area_first)) }
    private fun pasteSelection() {
        chooseTool(PaintTool.SELECT)
        if (document.paste()) selectAfterPaste() else message(ui(R.string.ui_paste_hint34))
    }

    private fun editAction(action: () -> Unit): Boolean {
        if (autosaving) { message(ui(R.string.ui_the_draft_is_saving_try_again_shortly));return false }
        try { action();return true }
        catch (error: OutOfMemoryError) { editFailed(error) }
        catch (error: IOException) { editFailed(error) }
        catch (error: IllegalArgumentException) { editFailed(error) }
        return false
    }

    private fun checkImageSize(width: Int, height: Int) {
        ImageMemoryPolicy.forDevice(this).check(width, height, if (::document.isInitialized) document.residentPixels else 0)
    }

    private fun editFailed(error: Throwable) {
        message(if (error is ImageSizeException) error.message!! else if (error is OutOfMemoryError) ui(R.string.ui_there_is_not_enough_memory_for_this_operation)
            else ui(R.string.ui_could_not_complete_the_edit, error.message ?: ui(R.string.ui_please_try_again)))
    }

    private fun backgroundEdit(action: () -> Unit) {
        if (busy) return
        beginIo()
        worker.execute {
            try { action() }
            catch (error: OutOfMemoryError) { runOnUiThread { if (!isDestroyed) editFailed(error) } }
            catch (error: Exception) { runOnUiThread { if (!isDestroyed) editFailed(error) } }
            finally { runOnUiThread { if (!isDestroyed) { endIo(); paintCanvas.invalidate() } } }
        }
    }

    private var colourPreviewOriginal: Pair<Int,Int>?=null
    private fun colourDialog(background: Boolean,advanced: Boolean=false) {
        colourPreviewOriginal=document.foreground to document.background
        AdvancedColourDialog(this,if(background) document.background else document.foreground,background,
            preview={colour ->if(background) document.background=colour else document.foreground=colour;updateColours(false)},
            paletteChanged={refreshCustomPalette()},closed={colourPreviewOriginal=null},initialMode=if(advanced) 1 else 0) {colour ->colourPreviewOriginal=null;setColour(colour,background)}.show()
    }
    private fun makeCustomPalette(parent: LinearLayout) {
        val row=LinearLayout(this).apply {tag="saved_palette_row";gravity=Gravity.CENTER_VERTICAL}
        val strip=LinearLayout(this)
        repeat(16) {index ->
            val cell=SavedColourCell(this).apply {tag="palette_custom_$index";isFocusable=true
                setOnClickListener {if(!busy) {
                    val store=CustomColours(this@ClassicPaintActivity)
                    if(store.has(index)) setColour(store.colour(index),false) else addColour(index)
                }}
                setOnLongClickListener {if(!busy) editPaletteColour(index);true}
            }
            customPaletteCells.add(cell);strip.addView(cell,LinearLayout.LayoutParams(dp(40),dp(40)).apply {setMargins(dp(2),dp(2),dp(2),dp(2))})
        }
        row.addView(HorizontalScrollView(this).apply {addView(strip)},LinearLayout.LayoutParams(0,dp(44),1f))
        row.addView(panelButton(ui(EditorCommand.ADD_COLOUR.labelId),"add_colour",R.drawable.classic_palette) {addColour()},LinearLayout.LayoutParams(-2,toolHeight))
        parent.addView(label(ui(R.string.ui_saved_palette23)));parent.addView(row);refreshCustomPalette()
    }
    private fun refreshCustomPalette() {
        val palette=CustomColours(this)
        customPaletteCells.forEachIndexed {index,cell ->
            cell.colour=if(palette.has(index)) palette.colour(index) else null
            cell.contentDescription=cell.colour?.let {ui(R.string.ui_colour,String.format(java.util.Locale.ROOT,"#%06X",it and 0xffffff))}
                ?: ui(R.string.ui_empty_palette26,index+1)
        }
    }
    private fun addColour(slot: Int?=null) {
        val store=CustomColours(this)
        val index=slot ?: (0 until 16).firstOrNull {!store.has(it)}
        if(index==null) {
            val entries=store.entries()
            EditorDialogBuilder(this).setTitle(ui(R.string.ui_replace_palette23))
                .setItems(entries.map {String.format(java.util.Locale.ROOT,"#%06X",it.second and 0xffffff)}.toTypedArray()) {_,which ->addColour(entries[which].first)}
                .setNegativeButton(ui(R.string.ui_cancel),null).show()
            return
        }
        colourPreviewOriginal=document.foreground to document.background
        AdvancedColourDialog(this,if(slot!=null && store.has(slot)) store.colour(slot) else document.foreground,false,
            preview={document.foreground=it;updateColours(false)},paletteChanged={refreshCustomPalette()},
            closed={colourPreviewOriginal?.let {document.foreground=it.first;updateColours(false)};colourPreviewOriginal=null},
            initialMode=1,addingToPalette=true,replacingPaletteColour=store.has(index)) {colour ->
                colourPreviewOriginal=null;store.replace(index,colour);refreshCustomPalette();setColour(colour,false)
            }.show()
    }
    private fun editPaletteColour(index: Int) {
        val store=CustomColours(this)
        if(!store.has(index)) {addColour(index);return}
        EditorDialogBuilder(this).setTitle(String.format(java.util.Locale.ROOT,"#%06X",store.colour(index) and 0xffffff))
            .setItems(arrayOf(ui(R.string.ui_background_colour),ui(R.string.ui_edit_colour26),ui(R.string.ui_remove_palette23))) {_,action ->
                when(action) {0->setColour(store.colour(index),true);1->addColour(index);2->{store.remove(index);refreshCustomPalette()}}
            }.setNegativeButton(ui(R.string.ui_cancel),null).show()
    }

    private fun dimensionsDialog(stretch: Boolean, fresh: Boolean) {
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(20), dp(6)) }
        val sizing = DimensionControls(this,ImageDimensions(document.bitmap.width,document.bitmap.height),locked = stretch)
        column.addView(sizing)
        if (!fresh) column.addView(label(if (stretch) ui(R.string.ui_scales_the_image_unlock_the_ratio_to_stretch) else ui(R.string.ui_keeps_pixels_at_the_top_left_smaller_canvas), 12f))
        column.addView(label(ui(R.string.ui_current_safe_budget_2f_mp, ImageMemoryPolicy.forDevice(this).maxPixels(document.residentPixels) / 1_000_000.0), 12f))
        val dialog = EditorDialogBuilder(this).setTitle(if (fresh) ui(R.string.ui_new_image) else if (stretch) ui(R.string.ui_resize_image_ab28be) else ui(R.string.ui_canvas_size_30460e)).setView(ScrollView(this).apply { addView(column) }).setNegativeButton(ui(R.string.ui_cancel), null).setPositiveButton(ui(R.string.ui_apply), null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val size = sizing.dimensions
            if (size == null) sizing.widthInput.error = ui(R.string.ui_enter_positive_dimensions)
            else editAction {
                checkImageSize(size.width,size.height); paintCanvas.applyPending()
                if (fresh) { document.newImage(size.width,size.height);unrestoredCreditSessionToken=null; documentName=DocumentName.Untitled;savedTarget=null } else document.resize(size.width,size.height,stretch)
                paintCanvas.fit(); updateStatus(); dialog.dismiss()
            }
        } }; dialog.show()
    }

    private fun selectAll() {
        chooseTool(PaintTool.SELECT)
        document.select(RectF(0f,0f,document.bitmap.width.toFloat(),document.bitmap.height.toFloat()))
    }
    private fun undoEdit() {
        val resizing = paintCanvas.trim != null
        if (!paintCanvas.cancelPending()) document.undo()
        if (resizing) chooseTool(paintCanvas.tool)
    }
    private fun redoEdit() {
        val resizing = paintCanvas.trim != null
        paintCanvas.cancelPending(); document.redo()
        if (resizing) chooseTool(paintCanvas.tool)
    }
    private fun trimCanvas() {
        paintCanvas.beginTrim(); showBoundsOptions()
    }
    private fun showBoundsOptions() {
        activeTab="Edit";sidebarExpanded=true;editCommands.visibility=View.GONE;editDetails.visibility=View.VISIBLE
        editDetails.removeAllViews()
        editDetails.addView(label(ui(R.string.ui_drag_out_to_expand_in_to_trim_drag),12f))
        editDetails.addView(label("").apply {tag="trim_dimensions"})
        fun finish() {editDetails.visibility=View.GONE;editCommands.visibility=View.VISIBLE;syncPanels()}
        editDetails.addView(button(ui(R.string.ui_apply_bounds),"trim_apply") {paintCanvas.applyTrim();finish()},LinearLayout.LayoutParams(-1,dp(48)))
        editDetails.addView(button(ui(R.string.ui_cancel),"trim_cancel") {paintCanvas.cancelTrim();finish()},LinearLayout.LayoutParams(-1,dp(48)))
        editDetails.addView(button(ui(R.string.ui_fit),"trim_fit") {paintCanvas.fit()},LinearLayout.LayoutParams(-1,dp(48)))
        if(VerticalText.uiVertical(this@ClassicPaintActivity)) VerticalUi.panel(editDetails)
        syncPanels();updateStatus()
    }
    override fun onKeyShortcut(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (event.isCtrlPressed && keyCode == android.view.KeyEvent.KEYCODE_A && !busy) { editAction { selectAll() }; return true }
        return super.onKeyShortcut(keyCode,event)
    }

    private fun showTextDialog(x: Float,y: Float) {
        TextStyleDialog(this,textSettings,document.foreground,document.background) { settings,face ->
            editAction {
                document.text(x,y,settings.text,settings.size,face,settings.box,settings.underline,settings.strike,
                    arrayOf(Paint.Align.LEFT,Paint.Align.CENTER,Paint.Align.RIGHT)[settings.alignment],settings.spacing,settings.direction,settings.glyphOrientation)
                textSettings=settings;scheduleAutosave()
            }
        }.show()
    }

    private fun confirmReplacement(openingFile: Boolean = false, action: () -> Unit) {
        // Committing a trim or shape can copy the whole canvas into undo history.
        // Leave it editable until Save is chosen or a replacement actually succeeds.
        if (!openingFile) paintCanvas.applyPending()
        else if (!busy && paintCanvas.hasActiveGesture) paintCanvas.pauseGesture()
        if (!document.dirty && !paintCanvas.hasPendingEdit && document.selection?.floating != true) {
            action()
            return
        }
        val prompt=EditorDialogBuilder(this).setTitle(ui(R.string.ui_save_your_changes))
            .setMessage(ui(R.string.ui_your_current_image_has_unsaved_changes))
            .setPositiveButton(ui(R.string.ui_save_a5d0d9)) { _, _ ->
                editAction {
                    if(openingFile) paintCanvas.applyPending()
                    afterSave = action
                    requestSave(false)
                }
            }
            .setNeutralButton(ui(R.string.ui_discard_changes23)) { _, _ -> action() }
            .setNegativeButton(ui(R.string.ui_keep_editing23), null).show()
        if(openingFile) {
            openPrompt=prompt
            autosaveHandler.removeCallbacks(saveDraft)
            prompt.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled=!busy
            prompt.setOnDismissListener {
                if(openPrompt===prompt) {
                    openPrompt=null
                    enqueuePendingDraft()
                    if(!isDestroyed) refreshCommandPanel("File")
                }
            }
        }
    }

    fun launchOpen(import: Boolean) {
        if (busy && (import || !autosaving || operationsInFlight!=1)) return
        if (!import) {
            if(awaitingOpenResult) return
            awaitingOpenResult=true
            autosaveHandler.removeCallbacks(saveDraft)
        }
        val launched=launchPicker(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // Some otherwise valid images are labelled as generic binary by providers.
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, if (import) IMPORT_IMAGE else OPEN_IMAGE)
        if (!import) {
            if (launched) draftCancellation?.set(true)
            else finishOpenPicker()
        }
    }

    private fun finishOpenPicker() {
        awaitingOpenResult=false
        enqueuePendingDraft()
        refreshCommandPanel("File")
    }

    private fun launchPicker(intent: Intent, request: Int): Boolean {
        try {
            try { startActivityForResult(intent, request) }
            catch (missing: ActivityNotFoundException) {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) throw missing
                startActivityForResult(Intent(intent).setAction(Intent.ACTION_GET_CONTENT), request)
            }
            return true
        } catch (_: ActivityNotFoundException) {
            afterSave = null
            message(ui(R.string.ui_android_could_not_find_a_file_picker_enable))
        } catch (e: SecurityException) {
            afterSave = null
            message(ui(R.string.ui_android_blocked_the_file_picker, e.message))
        }
        return false
    }

    private fun requestSave(jpeg: Boolean) {
        if(jpeg) {showSaveOptions(ImageFormat.JPEG);return}
        val target=savedTarget
        if(target==null) showSaveOptions(ImageFormat.PNG)
        else {exportOptions=target.options;isExporting=false;shareAfterSave=false;writeImage(target.uri)}
    }
    private fun showSaveOptions(format: ImageFormat,share: Boolean=false,export: Boolean=false) {
        val prefs=getSharedPreferences("export",MODE_PRIVATE)
        val remembered=savedTarget?.options?.takeIf {!export && it.format==format}
        SaveOptionsDialog(this,remembered ?: ExportOptions(format,prefs.getInt("quality",95),prefs.getBoolean("lossless",true),prefs.getBoolean("dither",true),prefs.getBoolean("tiff_compressed",true),prefs.getInt("ico_size",256),prefs.getInt("ascii_columns",100),prefs.getBoolean("ascii_invert",false)),share,
            confirm={request ->
                exportOptions=request.options;shareAfterSave=share;isExporting=export
                val savedPrefs=prefs.edit().putInt("quality",exportOptions.quality).putBoolean("dither",exportOptions.dither).putBoolean("tiff_compressed",exportOptions.tiffCompressed).putInt("ico_size",exportOptions.icoSize).putInt("ascii_columns",exportOptions.asciiColumns).putBoolean("ascii_invert",exportOptions.asciiInvert)
                if(exportOptions.format.supportsLossless) savedPrefs.putBoolean("lossless",exportOptions.lossless)
                savedPrefs.apply()
                chooseSaveLocation(request.fileName)
            },cancel={afterSave=null;shareAfterSave=false},initialFilename=filename,export=export,imageCredits=ImageCredit.text(document.imageCredits),
            legacyCredits=if(ImageCreditArchive.hasRecords(this)) ::showLegacyImageCredits else null).show()
    }
    private fun chooseSaveLocation(proposedName: String=filename) {
        launchPicker(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE);type=exportOptions.format.mime
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            putExtra(Intent.EXTRA_TITLE,ExportNames.withExtension(proposedName.ifBlank {ui(R.string.ui_untitled)},exportOptions.format))
        },SAVE_IMAGE)
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent);setIntent(intent)
        if(externalImageUri(intent)==null) return
        if(deferStartupInput()) {enqueueExternalImage(intent);deliverPendingInputs()}
        else handleExternalImage(intent)
    }
    private fun externalImageUri(incoming: Intent): Uri? = when(incoming.action) {
        Intent.ACTION_SEND -> incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        Intent.ACTION_VIEW,Intent.ACTION_EDIT -> incoming.data
        else -> null
    }
    private fun handleExternalImage(incoming: Intent) {
        val uri=externalImageUri(incoming) ?: return
        confirmReplacement {readImage(uri,false)}
    }

    fun exportSource() {
        launchPicker(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"; putExtra(Intent.EXTRA_TITLE, ui(R.string.ui_an_paint_source_zip))
        }, EXPORT_SOURCE)
    }

    private fun requestRecoveryExport() {
        val copies=if (autosaveBlocked) listOf(File(autosave.file.path+".bak").takeIf { it.isFile } ?: autosave.file) else autosave.recoveryCopies()
        fun choose(file: File) {
            recoveryExport=file
            launchPicker(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE);type="application/zip";putExtra(Intent.EXTRA_TITLE,ui(R.string.ui_an_paint_recovery_zip, file.lastModified()))
            },EXPORT_RECOVERY)
        }
        if (copies.size==1) choose(copies.first()) else if (copies.isNotEmpty()) EditorDialogBuilder(this)
            .setTitle(ui(R.string.ui_export_recovery_copy_144b8a)).setItems(copies.map { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.lastModified())) }.toTypedArray()) { _,i -> choose(copies[i]) }
            .setNegativeButton(ui(R.string.ui_cancel),null).show()
    }

    private fun openAssembly() {
        paintCanvas.applyPending()
        startActivityForResult(Intent(this,AssemblyActivity::class.java).putExtra("resident_pixels",document.residentPixels),ASSEMBLY_IMAGE)
    }

    public override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(deferStartupInput()) {
            pendingStartupEvents.add(Bundle().apply {putString("kind","result");putInt("request",requestCode);putInt("result",resultCode);putParcelable("data",data)})
            deliverPendingInputs()
        } else handleActivityResult(requestCode,resultCode,data)
    }
    private fun handleActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        if (requestCode==OPEN_IMAGE && awaitingOpenResult) finishOpenPicker()
        if (resultCode != RESULT_OK) {
            if(requestCode==GALLERY_IMAGE) {
                galleryCreditSessionToken?.let {token ->runCatching {CreditEditSession.open(filesDir,token,restoreDraft=false)}.getOrNull()?.let {
                    if(!it.accepted && !it.hasDraft) it.discard()
                }}
                galleryCreditSessionToken=null
            }
            if (requestCode == SAVE_IMAGE) { afterSave = null;shareAfterSave=false }; return }
        if(requestCode==LEGACY_CREDITS) {
            attachLegacyImageCredit(data?.getStringExtra(LegacyImageCreditsActivity.EXTRA_SELECTED_TOKEN));return
        }
        if(requestCode==GALLERY_IMAGE) {
            val token=data?.getStringExtra(CreditEditSession.EXTRA_SESSION)
            val expectedSession=galleryCreditSessionToken
            if((expectedSession!=null && token!=expectedSession) ||
                (expectedSession==null && data?.hasExtra(LegacyImageCreditsActivity.EXTRA_SELECTED_TOKEN)==true)) {
                message(ui(R.string.gallery_credit_could_not_save));return
            }
            val returnedSession=try {token?.let {CreditEditSession.open(filesDir,it,restoreDraft=false)}} catch(_: Exception) {
                message(ui(R.string.gallery_credit_could_not_save));return
            }
            // A late accepted result must not rewrite a fresh/replaced editor. A standalone
            // Gallery may still return an unedited image insertion; it carries no credit edits.
            if(returnedSession!=null && expectedSession==null &&
                (returnedSession.accepted || returnedSession.edits.isNotEmpty() || data?.hasExtra("gallery_file")!=true)) {
                message(ui(R.string.gallery_credit_could_not_save));return
            }
            val encoded=data?.getStringExtra("document_image_credits")
            if(returnedSession==null && encoded!=null) {
                message(ui(R.string.gallery_credit_could_not_save));return
            }
            if(returnedSession!=null) {
                try {
                    val edits=returnedSession.edits
                    document.editImageCredits(edits) // Validate all sources before mutating any of them.
                    if(edits.isNotEmpty())unrestoredCreditSessionToken=null
                    if(token!=null && returnedSession!=null) {
                        returnedSession.adoptionReceipt?.let {adoptedCreditSessions[token]=it}
                        if(!returnedSession.accepted && !returnedSession.hasDraft) returnedSession.discard()
                    }
                } catch(_: IllegalArgumentException) {message(ui(R.string.gallery_credit_too_large));return}
                  catch(_: org.json.JSONException) {message(ui(R.string.ui_invalid_autosave_metadata));return}
            }
            galleryCreditSessionToken=null
            if(data?.hasExtra(LegacyImageCreditsActivity.EXTRA_SELECTED_TOKEN)==true) {
                attachLegacyImageCredit(data.getStringExtra(LegacyImageCreditsActivity.EXTRA_SELECTED_TOKEN))
                if(data.hasExtra("gallery_file")!=true)return
            }
            if(data?.hasExtra("gallery_file")!=true && (returnedSession!=null || encoded!=null)) return
            val file=data?.getStringExtra("gallery_file")?.let {File(cacheDir,it)}
            val source=data?.getStringExtra("gallery_source")
            val provider=IllustrationSource.fromId(data?.getStringExtra("gallery_provider"))
            val page=data?.getStringExtra("gallery_page").orEmpty()
            val title=data?.getStringExtra("gallery_title").orEmpty().take(512)
            if(file==null || file.parentFile!=cacheDir || !file.name.startsWith("gallery-") || !file.isFile || source==null || !provider.allowsImage(Uri.parse(source)) || (provider!=IllustrationSource.CATROBAT && !provider.isArtworkPage(Uri.parse(page)))) {message(ui(R.string.ui_the_gallery_image_is_unavailable));return}
            // Retain an existing user edit on reinsertion. Metadata alone is not a
            // document association: paste() adopts the credit only after decoding succeeds.
            val importedCredit=if(provider==IllustrationSource.COMMONS)
                CommonsAttribution.cached(this,source)?.text(imported=true) else null
            val credit=document.imageCredits.firstOrNull {it.source==source} ?: ImageCredit(source,importedCredit ?: GalleryCredits.credit(source,title,provider,page,
                data?.getStringExtra("gallery_author").orEmpty().take(1024),
                data?.getStringExtra("gallery_licence").orEmpty().take(4096),
                data?.getStringExtra("gallery_author_url").orEmpty().take(4096)))
            readImage(Uri.fromFile(file),true,deleteAfterCopy=true,credits=listOf(credit),
                whiteBacking=provider==IllustrationSource.COMMONS);return
        }
        if (requestCode == ASSEMBLY_IMAGE) {
            val name = data?.getStringExtra("assembly_output")
            val file = name?.let { File(filesDir,it) }
            if (file == null || file.parentFile != filesDir || !file.name.startsWith("assembly-output-") || !file.isFile) { message(ui(R.string.ui_the_assembly_output_is_unavailable_reopen_image_assembly)); return }
            readImage(Uri.fromFile(file),false,asEdit = true,deleteAfterCopy = true); return
        }
        val uri = data?.data ?: data?.clipData?.getItemAt(0)?.uri
        if (uri == null) { message(ui(R.string.ui_the_picker_returned_no_file_please_choose_the)); afterSave = null; return }
        when (requestCode) {
            OPEN_IMAGE, IMPORT_IMAGE -> readImage(uri, requestCode == IMPORT_IMAGE)
            SAVE_IMAGE -> {
                if(!isExporting) try {
                    val flags=(data?.flags ?: 0) and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    if(flags!=0) contentResolver.takePersistableUriPermission(uri,flags)
                } catch(_: SecurityException) { /* Some providers grant session-only access. */ }
                writeImage(uri)
            }
            EXPORT_SOURCE -> exportSourceTo(uri)
            EXPORT_RECOVERY -> exportRecoveryTo(uri)
        }
    }

    private fun readImage(uri: Uri, import: Boolean, asEdit: Boolean = false, deleteAfterCopy: Boolean = false,credits: List<ImageCredit> = emptyList(),whiteBacking: Boolean = false) {
        beginIo()
        worker.execute {
            var temporary: File? = null
            try {
                val cached = File.createTempFile("classic-import-", ".image", cacheDir)
                temporary = cached
                contentResolver.openInputStream(uri)?.use { ImportFiles.copy(it,cached) }
                    ?: throw IOException(ui(R.string.ui_the_selected_provider_did_not_return_any_image))
                val name=if(asEdit) ui(R.string.ui_assembly_png) else displayName(uri)
                if(deleteAfterCopy) File(uri.path!!).delete()
                temporary=null
                runOnUiThread {
                    if(isDestroyed || isFinishing) cached.delete()
                    else {
                        val selection=ImportSelection(this,worker,{document.residentPixels},
                            selected={source ->
                                importSelection=null;pendingImportFile=source.file
                                val plan=ImportPlan.create(source.dimensions,source.dimensions)
                                if(source.accepts(ImageMemoryPolicy.forDevice(this),plan,document.residentPixels)) decodeImage(source,import,source.dimensions,asEdit,credits,whiteBacking)
                                else askToResize(source,import,asEdit=asEdit,credits=credits,whiteBacking=whiteBacking)
                            },cancelled={importSelection=null;endIo()},failed={error ->
                                importSelection=null;ioFailed(ui(R.string.ui_could_not_open_image),error)
                            })
                        importSelection=selection;selection.start(cached,name)
                    }
                }
            } catch (e: Exception) { ioFailed(ui(R.string.ui_could_not_open_image), e) }
            catch (e: OutOfMemoryError) { ioFailed(ui(R.string.ui_not_enough_memory_to_inspect_this_image), e) }
            finally { temporary?.delete() }
        }
    }

    private fun askToResize(source: ImportedImage, import: Boolean, previousAttempt: ImageDimensions? = null, asEdit: Boolean = false,credits: List<ImageCredit> = emptyList(),whiteBacking: Boolean = false) {
        if (isDestroyed || isFinishing) { source.file.delete(); return }
        resizeDialog = ImageResizeDialog(this,source.dimensions,document.residentPixels,
            { ImageMemoryPolicy.forDevice(this) },previousAttempt,
            resize = { size -> resizeDialog = null; decodeImage(source,import,size,asEdit,credits,whiteBacking) },
            cancel = { resizeDialog = null; source.file.delete(); pendingImportFile=null; if (!isDestroyed) endIo() },
            memoryRequirements = source.memoryRequirements
        ).show()
    }

    private fun decodeImage(source: ImportedImage, import: Boolean, target: ImageDimensions, asEdit: Boolean = false,credits: List<ImageCredit> = emptyList(),whiteBacking: Boolean = false) {
        worker.execute {
            try {
                val plan = ImportPlan.create(source.dimensions,target)
                val policy=ImageMemoryPolicy.forDevice(this)
                source.checkImport(policy,plan,document.residentPixels)
                val bitmap = source.decode(plan,policy.workingBytes,document.residentPixels)
                // White fills transparent areas *in place* without altering opaque raster pixels or resampling.
                if(whiteBacking) android.graphics.Canvas(bitmap).drawColor(android.graphics.Color.WHITE,android.graphics.PorterDuff.Mode.DST_OVER)
                source.file.delete()
                runOnUiThread {
                    pendingImportFile=null
                    if (!isDestroyed && !isFinishing) {
                        try {
                            if (import) {
                                chooseTool(PaintTool.SELECT)
                                document.paste(bitmap, takeOwnership = true, credits = credits)
                                // Include the whole floating image and its handles, even outside the canvas.
                                // Refit after the selection drawer changes the available viewport.
                                paintCanvas.fit();paintCanvas.post { if(!isDestroyed && document.selection!=null) paintCanvas.fit() }
                            }
                            // An assembly result replaces every canvas pixel. Preserve the previous
                            // image and its credits in Undo, but do not attribute the new composite
                            // to unrelated gallery sources from the previous canvas.
                            else {
                                document.replace(bitmap,asEdit,retainCredits=false,historyCleanup=worker)
                                paintCanvas.cancelPending()
                                unrestoredCreditSessionToken=null
                                documentName=DocumentName.Named(source.name)
                                savedTarget=null
                                paintCanvas.fit()
                            }
                            endIo()
                        } catch (error: Exception) {
                            if (document.bitmap !== bitmap && document.selection?.image !== bitmap) bitmap.recycle()
                            ioFailed(ui(R.string.ui_could_not_open_image), error)
                        } catch (error: OutOfMemoryError) {
                            if (document.bitmap !== bitmap && document.selection?.image !== bitmap) bitmap.recycle()
                            ioFailed(ui(R.string.ui_not_enough_memory_to_finish_opening_this_image), error)
                        }
                    } else bitmap.recycle()
                }
            } catch (_: ImageSizeException) {
                // Device memory may change while the user considers the proposed size.
                runOnUiThread { askToResize(source,import,target,asEdit,credits,whiteBacking) }
            } catch (_: OutOfMemoryError) {
                // A budget is an estimate, not a guarantee. Offer a smaller copy after an allocation failure too.
                runOnUiThread { askToResize(source,import,target,asEdit,credits,whiteBacking) }
            } catch (e: Exception) { source.file.delete(); ioFailed(ui(R.string.ui_could_not_open_image), e) }
        }
    }

    private fun writeImage(uri: Uri) {
        paintCanvas.applyPending()
        beginIo()
        val snapshot=document.bitmap
        val options=exportOptions;val exporting=isExporting;val sharing=shareAfterSave;shareAfterSave=false
        worker.execute {
            var encoded: File?=null
            try {
                val directory=File(cacheDir,"images").apply {mkdirs()}
                val file=File.createTempFile("AN-Paint-",options.format.extension,directory);encoded=file
                ImageExporter.encode(snapshot,file,options,ImageMemoryPolicy.forDevice(this).workingBytes)
                contentResolver.openOutputStream(uri,"wt")?.use {output -> file.inputStream().use {it.copyTo(output)}}
                    ?: throw IOException(ui(R.string.ui_the_selected_location_is_not_writable))
                val name=displayName(uri)
                if(sharing) encoded=null
                runOnUiThread {if(!isDestroyed) {
                    if(!exporting) {documentName=DocumentName.Named(name);savedTarget=SavedTarget(uri,name,options);document.markSaved();scheduleAutosave()};endIo();LocaleTypography.showMessage(this,ui(R.string.ui_saved, name),Toast.LENGTH_SHORT)
                    if(sharing) shareSavedImage(file,options.format)
                    val action=afterSave;afterSave=null
                    if(exporting && action!=null) message(ui(R.string.ui_export_did_not_save23)) else action?.invoke()
                }}
            } catch(error: Exception) {ioFailed(ui(R.string.ui_could_not_save_image),error)}
              catch(error: OutOfMemoryError) {ioFailed(ui(R.string.ui_not_enough_memory_to_save_in_this_format),error)}
            finally {encoded?.delete()}
        }
    }
    private fun shareSavedImage(file: File,format: ImageFormat) {
        try {
            val uri=androidx.core.content.FileProvider.getUriForFile(this,"$packageName.fileprovider",file)
            val send=Intent(Intent.ACTION_SEND).apply {
                type=format.mime;putExtra(Intent.EXTRA_STREAM,uri)
                clipData=android.content.ClipData.newRawUri(ui(R.string.ui_an_paint_image),uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send,ui(R.string.ui_share_saved_image)))
        } catch(error: Exception) {message(ui(R.string.ui_the_image_was_saved_but_android_could_not, error.message))}
    }

    private fun exportSourceTo(uri: Uri) {
        beginIo()
        worker.execute {
            try {
                assets.open(SOURCE_ASSET).use { source -> contentResolver.openOutputStream(uri, "wt")?.use { source.copyTo(it) } ?: throw IOException(ui(R.string.ui_this_location_is_not_writable)) }
                runOnUiThread { if (!isDestroyed) { endIo(); message(ui(R.string.ui_source_code_exported_including_build_scripts_and_licence)) } }
            } catch (e: Exception) { ioFailed(ui(R.string.ui_could_not_export_source_code), e) }
        }
    }

    private fun exportRecoveryTo(uri: Uri) {
        val file=recoveryExport ?: return
        beginIo()
        worker.execute {
            try {
                file.inputStream().use { source -> contentResolver.openOutputStream(uri,"wt")?.use { source.copyTo(it) } ?: throw IOException(ui(R.string.ui_this_location_is_not_writable)) }
                runOnUiThread { if (!isDestroyed) { endIo();message(ui(R.string.ui_recovery_copy_exported_unverified)) } }
            } catch (e: Exception) { ioFailed(ui(R.string.ui_could_not_export_the_recovery_copy),e) }
        }
    }

    private fun displayName(uri: Uri): String {
        try { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) return cursor.getString(index) ?: ui(R.string.ui_menu_image)
        } } catch (_: Exception) { /* Display metadata is optional. */ }
        return uri.lastPathSegment?.substringAfterLast('/') ?: ui(R.string.ui_menu_image)
    }
    private fun beginIo() { operationsInFlight++; busy = true; lastIoError = null; paintCanvas.isEnabled = false; updateStatus() }
    private fun endIo() {
        operationsInFlight = (operationsInFlight - 1).coerceAtLeast(0)
        busy = operationsInFlight > 0
        paintCanvas.isEnabled = !busy
        openPrompt?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled=!busy
        updateStatus()
        enqueuePendingDraft()
        if (!busy) deliverPendingInputs()
    }
    private fun ioFailed(prefix: String, e: Throwable) {
        runOnUiThread { if (!isDestroyed) { afterSave = null; endIo(); lastIoError = "$prefix. ${e.message ?: ui(R.string.ui_try_a_different_file_or_location)}"; message(lastIoError!!) } }
    }
    private fun setColour(colour: Int,background: Boolean) {
        if(background) document.background=colour else document.foreground=colour
        recentColours.add(colour);refreshRecentColours();updateColours()
    }
    private fun refreshRecentColours() {
        recentCells.forEachIndexed { index,cell ->
            val colour=recentColours.colours.getOrNull(index)
            cell.background=GradientDrawable().apply { setColor(colour ?: EditorColours.surface);setStroke(dp(2),EditorColours.outline) }
            cell.isEnabled=colour!=null
            cell.contentDescription=if(colour==null) ui(R.string.ui_recent_colour_empty, ui(R.string.ui_display_integer, index+1)) else ui(R.string.ui_recent_colour_d_06x_tap_foreground_hold_background,index+1,colour and 0xffffff)
        }
    }
    private fun showLegacyImageCredits() {
        startActivityForResult(Intent(this,LegacyImageCreditsActivity::class.java),LEGACY_CREDITS)
    }

    private fun attachLegacyImageCredit(token: String?) {
        val credit=ImageCreditArchive.find(this,token) ?: return
        if(busy) {message(ui(if(autosaving) R.string.ui_the_draft_is_saving_try_again_shortly
            else R.string.ui_please_wait_for_the_current_operation));return}
        if(credit.source.isBlank()) {message(ui(R.string.ui_could_not_complete_the_operation));return}
        editAction {
            val added=try {
                document.attachImageCredit(credit) {projected ->
                    AutosaveStore.metadataBytes(draftMetadata().put("image_credits",projected))
                    HistoryArchive.validate(document.historySnapshot())
                }
            } catch(_: IllegalArgumentException) {
                message(ui(R.string.gallery_credit_too_large));return@editAction
            }
            LocaleTypography.showMessage(this,ui(if(added) R.string.legacy_credits_added
                else R.string.legacy_credits_existing),Toast.LENGTH_SHORT,paintCanvas)
        }
    }

    private fun creditEditContext()=CreditEditContext(draftMetadata(),HistoryArchive.manifest(document.historySnapshot()))
    private fun showImageCredits(draft: GalleryCredits.EditorDraft?=null) {showImageCredits(draft,null)}
    private fun showImageCredits(draft: GalleryCredits.EditorDraft?,restoredSession: CreditEditSession?) {
        if(imageCreditEditor?.dialog?.isShowing==true)return
        if(document.imageCredits.isEmpty()) {GalleryCredits.showEditor(this,emptyList(),document::editImageCredit);return}
        try {
            val session=restoredSession ?: imageCreditSession?.takeIf {draft!=null}
                ?: CreditEditSession.create(filesDir,document.imageCredits,creditEditContext())
            val editor=GalleryCredits.showEditor(this,document.imageCredits,draft,onEdit={source,text ->
                val edits=listOf(ImageCredit(source,text))
                document.validateImageCreditEdits(edits)
                session.edit(source,text) {ImageCreditArchive.retainAccepted(this,it)}
                document.editImageCredits(edits)
                session.adoptionReceipt?.let {adoptedCreditSessions[session.token]=it}
            },onDismiss={
                try {
                    session.saveDraft(null)
                    if(!session.accepted) session.discard()
                } catch(_: Exception) {message(ui(R.string.gallery_credit_could_not_save))}
                imageCreditSession=null
            })
            if(editor!=null) {
                imageCreditSession=session;imageCreditEditor=editor
                // Establish ownership only after the editor exists. Either successful restore
                // or a fresh editor supersedes retry state; failed construction keeps it.
                // No old session/archive file is deleted by changing this association.
                unrestoredCreditSessionToken=null
            }
        } catch(_: Exception) {message(ui(R.string.gallery_credit_could_not_save))}
    }
    private fun preserveCreditEditor() {
        try {
            val field=imageCreditEditor?.takeIf {it.dialog.isShowing}?.snapshot?.invoke() ?: return
            imageCreditSession?.saveDraft(field)
        } catch(_: Exception) {
            LocaleTypography.showMessage(this,ui(R.string.gallery_credit_could_not_save),Toast.LENGTH_LONG,
                imageCreditEditor?.dialog?.window?.decorView)
        }
    }
    private fun creditAdoptionReceipts(metadata: JSONObject,history: RasterHistory.Snapshot): Map<String,CreditEditSession.AdoptionReceipt> {
        return adoptedCreditSessions.filter {(token,receipt) ->runCatching {
            val session=CreditEditSession.open(filesDir,token,restoreDraft=false)
            session.revision==receipt.revision && session.acceptedSnapshot==receipt.snapshotToken && session.representedBy(metadata,history)
        }.getOrDefault(false)}
    }
    private fun retireCreditSessions(receipts: Map<String,CreditEditSession.AdoptionReceipt>,metadata: JSONObject,history: RasterHistory.Snapshot) {
        receipts.forEach {(token,receipt) ->
            // Only exact values in this successful autosave can release explicitly owned snapshots.
            // A captured receipt cannot grow to include a newer Save.
            runCatching {ImageCreditArchive.releaseAfterAdoption(this,receipt,metadata,history)}
            runCatching {CreditEditSession.open(filesDir,token,restoreDraft=false).retireAfterAdoption(receipt.revision)}
        }
    }
    private fun showCursorHelp() {
        message(ui(R.string.ui_cursor_help31)+"\n\n"+ui(R.string.ui_cursor_tap_hint37)+"\n\n"+ui(R.string.ui_cursor_marker_help31))
    }
    private fun populateCursorOptions() {
        cursorOptionsHost.removeAllViews()
        val column=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;isBaselineAligned=false;setPadding(dp(8),dp(4),dp(8),dp(8));tag="cursor_settings_panel"}
        column.addView(button(ui(if(paintCanvas.cursorMode) R.string.ui_disable_cursor_drawing33 else R.string.ui_enable_cursor_drawing),"cursor_mode_enabled") {
            val on=!paintCanvas.cursorMode
            paintCanvas.setCursorMode(on);showToolOptions(paintCanvas.tool)
            cursorOptionsExpanded=true;populateCursorOptions();selectTab("View");scheduleAutosave()
            if(on) LocaleTypography.showMessage(this@ClassicPaintActivity,ui(R.string.ui_cursor_pan_move32)+"\n"+ui(R.string.ui_cursor_tap_hint37),Toast.LENGTH_LONG)
        })
        column.addView(button(ui(R.string.ui_how_to_use),"cursor_help") {showCursorHelp()})
        val shapeRow=LinearLayout(this).apply {gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false}
        shapeRow.addView(label(ui(R.string.ui_cursor_shape31)),LinearLayout.LayoutParams(0,-2,1f))
        shapeRow.addView(Spinner(this).apply {
            tag="cursor_shape";contentDescription=ui(R.string.ui_cursor_shape31)
            adapter=ArrayAdapter(this@ClassicPaintActivity,android.R.layout.simple_spinner_dropdown_item,listOf(ui(R.string.ui_round),ui(R.string.ui_square)))
            setSelection(paintCanvas.cursorShape)
            onItemSelectedListener=object: AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?)=Unit
                override fun onItemSelected(parent: AdapterView<*>?,view: View?,position: Int,id: Long) {
                    paintCanvas.cursorShape=position;paintCanvas.invalidate();scheduleAutosave()
                }
            }
        },LinearLayout.LayoutParams(0,dp(48),1f))
        column.addView(shapeRow)
        column.addView(CheckBox(this).apply {
            tag="cursor_magnifier_enabled";text=ui(R.string.ui_show_magnified_drawing_preview);isChecked=paintCanvas.cursorMagnifier
            setOnCheckedChangeListener {_,on ->paintCanvas.cursorMagnifier=on;paintCanvas.invalidate();scheduleAutosave()}
        })
        column.addView(NumericSlider(this,ui(R.string.ui_magnification),(paintCanvas.previewMagnification*100).toInt(),100,400) {
            paintCanvas.previewMagnification=it/100f;paintCanvas.invalidate();scheduleAutosave()
        }.apply {tag="cursor_magnification"})
        column.addView(NumericSlider(this,ui(R.string.ui_cursor_marker_size31),(paintCanvas.cursorMarkerScale*100).toInt(),100,200) {
            paintCanvas.cursorMarkerScale=it/100f;paintCanvas.invalidate();scheduleAutosave()
        }.apply {tag="cursor_marker_size"})
        val content=if(VerticalText.uiVertical(this@ClassicPaintActivity)) {VerticalUi.panel(column);ColumnScrollView(this).apply {addView(column)}} else column
        cursorOptionsHost.addView(content)
    }
    private fun showDrawingSettings(preview: Boolean) {
        val column=LinearLayout(this).apply {orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),dp(8))}
        fun toggle(title: String,value: Boolean,controlTag: String?=null,change: (Boolean)->Unit) {
            column.addView(CheckBox(this).apply {tag=controlTag;text=title;isChecked=value;setOnCheckedChangeListener {_,on -> change(on);paintCanvas.invalidate();scheduleAutosave()} })
        }
        if(preview) {
            toggle(ui(R.string.ui_show_magnified_drawing_preview),paintCanvas.activeMagnifier,"magnifier_enabled") {
                paintCanvas.activeMagnifier=it
                populateCursorOptions()
            }
            column.addView(NumericSlider(this,ui(R.string.ui_magnification),(paintCanvas.previewMagnification*100).toInt(),100,400) {
                paintCanvas.previewMagnification=it/100f;paintCanvas.invalidate();scheduleAutosave()
            }.apply {tag="preview_magnification"})
        } else {
            toggle(ui(R.string.ui_smooth_freehand_strokes),document.strokeSmoothing) { document.strokeSmoothing=it }
            toggle(ui(R.string.ui_smooth_pixel_edges_anti_aliasing),document.antialiasing) { document.antialiasing=it }
            column.addView(label(ui(R.string.ui_pencil_crisp_adjustable_strokes)))
        }
        EditorDialogBuilder(this).setTitle(if(preview) ui(R.string.ui_magnified_preview_ea9209) else ui(R.string.ui_drawing_settings_d900c6))
            .setView(ScrollView(this).apply {addView(column)}).setPositiveButton(ui(R.string.ui_done),null).show()
    }
    private fun syncFullscreen() {
        if(!::root.isInitialized) return
        for(i in 0 until root.childCount) root.getChildAt(i).let { it.visibility=if(fullscreen && it.tag!="workspace_overlay") View.GONE else View.VISIBLE }
        syncPanels()
        root.findViewWithTag<View>("vertical_status_rail")?.visibility=if(fullscreen) View.GONE else View.VISIBLE
        root.findViewWithTag<View>("vertical_ribbon_rail")?.visibility=if(fullscreen) View.GONE else View.VISIBLE
        sidebarToggle.visibility=if(fullscreen) View.GONE else View.VISIBLE
        val workspace=root.findViewWithTag<FrameLayout>("workspace_overlay")
        workspace.findViewWithTag<View>("leave_fullscreen")?.let {workspace.removeView(it)}
        if(fullscreen) workspace.addView(button(ui(R.string.ui_show_controls),"leave_fullscreen") {fullscreen=false;syncFullscreen()},FrameLayout.LayoutParams(-2,if(VerticalText.uiVertical(this@ClassicPaintActivity)) -2 else dp(48),Gravity.TOP or Gravity.END))
        window.decorView.systemUiVisibility=if(fullscreen) View.SYSTEM_UI_FLAG_FULLSCREEN else View.SYSTEM_UI_FLAG_VISIBLE
    }
    private fun showHelp() = message(ui(R.string.ui_help23))
    private fun message(text: String) { if (!isFinishing && !isDestroyed) EditorDialogBuilder(this).setTitle("AN Paint").setMessage(text).setPositiveButton(ui(R.string.ui_ok), null).show() }

    private fun scheduleAutosave() {
        if (!autosaveReady || autosaveBlocked || isDestroyed) return
        draftGeneration++;draftStatus=UiMessage.Resource(R.string.ui_draft_pending)
        enqueuePendingDraft()
    }

    // A normal background transition still saves, including while the prompt
    // is visible. Only a launched replacement picker defers the stop write.
    private fun draftDue() = autosaveReady && !autosaveBlocked && !isDestroyed &&
        !awaitingOpenResult && (openPrompt==null || stopped) &&
        draftGeneration!=savedDraftGeneration && draftGeneration!=failedDraftGeneration

    private fun enqueuePendingDraft() {
        autosaveHandler.removeCallbacks(saveDraft)
        if (!busy && draftDue()) autosaveHandler.postDelayed(saveDraft,if (stopped) 0 else 1500)
    }
    private fun draftMetadata(): JSONObject = JSONObject().apply {
        put("version",1);documentName.writeTo(this);put("dirty",document.dirty)
        put("image_credits",document.imageCreditsState())
        savedTarget?.let {put("save_target",it.json())}
        put("foreground",colourPreviewOriginal?.first ?: document.foreground);put("background",colourPreviewOriginal?.second ?: document.background)
        put("corner_radius",document.cornerRadius.toDouble());put("stroke_width",document.strokeWidth.toDouble());put("brush_tip",document.brushTip);put("shape_style",document.shapeStyle)
        put("tolerance",document.tolerance.toDouble());put("watercolor_strength",document.watercolorStrength)
        put("stroke_smoothing",document.strokeSmoothing);put("antialiasing",document.antialiasing);put("spray_radius",document.sprayRadius.toDouble())
        put("canvas",paintCanvas.draftState());put("text_settings",textSettings.json());put("saved_at",System.currentTimeMillis())
        document.selection?.takeIf { it.floating }?.let { s -> put("floating_rect",JSONArray(listOf(s.rect.left,s.rect.top,s.rect.right,s.rect.bottom)));put("floating_rotation",s.rotation.toDouble());s.outline?.let { put("selection_outline",SelectionOutline.write(it)) } }
    }
    private fun saveDraftIfReady() {
        if (busy || !draftDue()) return // endIo rechecks pending generations.
        if (paintCanvas.hasActiveGesture) { autosaveHandler.postDelayed(saveDraft,400);return }
        val generation=draftGeneration
        val image=document.bitmap
        val floating=document.selection?.takeIf { it.floating }?.image
        val metadata=draftMetadata()
        val history=document.historySnapshot()
        val creditSessions=creditAdoptionReceipts(metadata,history)
        val cancellation=AtomicBoolean()
        draftCancellation=cancellation
        autosaving=true;beginIo()
        openPrompt?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled=false
        autosave.submitWrite(worker) {
            var error: Throwable?=null
            var cancelled=false
            try {
                autosave.write(image,floating,metadata,history,cancellation::get)
                savedDraftGeneration=generation
                retireCreditSessions(creditSessions,metadata,history)
                File(filesDir,"classic-recovery.png").delete()
            } catch (_: AutosaveStore.WriteCancelled) { cancelled=true }
              catch (e: Exception) { error=e } catch (e: OutOfMemoryError) { error=e }
            val failure=error
            runOnUiThread { if (!isDestroyed) {
                draftCancellation=null
                autosaving=false
                if (cancelled) draftStatus=UiMessage.Resource(R.string.ui_draft_pending)
                else if (failure==null) { creditSessions.forEach {(token,revision) ->if(adoptedCreditSessions[token]==revision) adoptedCreditSessions.remove(token)};draftStatus=UiMessage.Resource(R.string.ui_draft_saved);autosaveError=null }
                else { failedDraftGeneration=generation;autosaveError=failure.message?.let {UiMessage.Literal(it)};draftStatus=UiMessage.Resource(R.string.ui_autosave_failed_use_save) }
                endIo()
            } }
        }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        if(pendingStartupEvents.isNotEmpty()) outState.putParcelableArrayList("startup_events",ArrayList(pendingStartupEvents))
        preserveCreditEditor()
        (imageCreditSession?.token ?: unrestoredCreditSessionToken)?.let {outState.putString("main_credit_session",it)}
        galleryCreditSessionToken?.let {outState.putString("gallery_credit_session",it)}
        outState.putInt("export_format",exportOptions.format.ordinal);outState.putInt("export_quality",exportOptions.quality);outState.putBoolean("export_lossless",exportOptions.lossless);outState.putBoolean("export_dither",exportOptions.dither);outState.putBoolean("export_tiff_compressed",exportOptions.tiffCompressed);outState.putInt("export_ico_size",exportOptions.icoSize);outState.putInt("export_ascii_columns",exportOptions.asciiColumns);outState.putBoolean("export_ascii_invert",exportOptions.asciiInvert);outState.putBoolean("share_after_save",shareAfterSave);outState.putBoolean("is_exporting",isExporting); super.onSaveInstanceState(outState) }
    override fun onStart() { super.onStart();stopped=false }
    override fun onStop() {
        preserveCreditEditor()
        super.onStop();stopped=true
        if (::document.isInitialized && autosaveReady) {
            if (!busy) paintCanvas.pauseGesture()
            if (!awaitingOpenResult) {
                scheduleAutosave();autosaveHandler.removeCallbacks(saveDraft);saveDraftIfReady()
            }
        }
    }
    override fun onBackPressed() { if(!startupReady) {finish();return}; if(fullscreen) {fullscreen=false;syncFullscreen()} else if (!busy) confirmReplacement { finish() } }
    override fun onDestroy() {
        if(::root.isInitialized) root.removeCallbacks(statusAfterLayout)
        if(!startupReady) {
            // No placeholder owns the durable draft. The worker releases any unpublished
            // document after it finishes, without writing or waiting on the main thread.
            if(::startup.isInitialized) startup.cancel()
            worker.shutdown();super.onDestroy();return
        }
        openPrompt?.setOnDismissListener(null);openPrompt?.dismiss();openPrompt=null
        imageCreditEditor?.dismissForRecreation();imageCreditEditor=null
        creditSessionRestoreError?.dismiss();creditSessionRestoreError=null
        importSelection?.dispose();importSelection=null
        resizeDialog?.dismiss();resizeDialog=null;pendingImportFile?.delete();pendingImportFile=null
        autosaveReady=false;autosaveHandler.removeCallbacksAndMessages(null);document.changed={}
        val metadata=draftMetadata();val generation=draftGeneration
        val history=document.historySnapshot()
        val creditSessions=creditAdoptionReceipts(metadata,history)
        // Join this queued final save from the replacement Activity before it reads
        // the draft. The handover finishes on the worker without a main-thread callback.
        if (!busy && generation==savedDraftGeneration) document.close() else autosave.submitWrite(worker) {
            try {
                if (!autosaveBlocked && generation!=savedDraftGeneration) {
                    autosave.write(document.bitmap,document.selection?.takeIf { it.floating }?.image,metadata,history)
                    retireCreditSessions(creditSessions,metadata,history)
                }
            } catch (_: Exception) { } catch (_: OutOfMemoryError) { }
            finally { document.close() }
        }
        worker.shutdown();super.onDestroy()
    }
}
