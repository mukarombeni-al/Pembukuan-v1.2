package id.pembukuan

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.room.withTransaction
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle

val Green = Color(0xFF1B9A4B)
val DarkGreen = Color(0xFF0F7A39)
val Red = Color(0xFFE53935)
val BgGray = Color(0xFFF2F4F3)
val Cream = Color(0xFFFFF4E6)
const val LOW_STOCK = 5
const val PIN_LEN = 4
val expenseCats = listOf("Listrik", "Sewa", "Gaji", "Transport", "Plastik/Kemasan", "Lainnya")

class VM(app: Application) : AndroidViewModel(app) {
    private val db = AppDb.get(app)
    private val dao = db.dao()
    private val sp = app.getSharedPreferences("toko", 0)

    val products = dao.products().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val trxs = dao.trxs().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val items = dao.items().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val moves = dao.moves().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    var shop by mutableStateOf(
        Shop(
            name = sp.getString("name", "Toko Kelontong") ?: "Toko Kelontong",
            address = sp.getString("addr", "") ?: "",
            phone = sp.getString("phone", "") ?: "",
            footer = sp.getString("footer", "Terima kasih sudah berbelanja") ?: "",
            prefix = sp.getString("prefix", "INV-") ?: "INV-"
        )
    )
    val storeName: String get() = shop.name

    // ---- Kunci PIN (disimpan sebagai hash + salt, bukan angka asli) ----
    var hasPin by mutableStateOf(sp.contains("pin_hash"))
    var lockOn by mutableStateOf(sp.getBoolean("pin_on", true))
    var unlocked by mutableStateOf(false)

    private fun hashPin(pin: String, salt: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest((salt + pin).toByteArray()).joinToString("") { "%02x".format(it) }

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        sp.edit().putString("pin_salt", salt).putString("pin_hash", hashPin(pin, salt))
            .putBoolean("pin_on", true).apply()
        hasPin = true; lockOn = true; unlocked = true
    }

    fun checkPin(pin: String): Boolean {
        val salt = sp.getString("pin_salt", "") ?: ""
        return hashPin(pin, salt) == (sp.getString("pin_hash", "") ?: "")
    }

    fun setLock(on: Boolean) {
        sp.edit().putBoolean("pin_on", on).apply()
        lockOn = on
    }

    fun saveShop(s: Shop) {
        shop = s
        sp.edit().putString("name", s.name).putString("addr", s.address)
            .putString("phone", s.phone).putString("footer", s.footer)
            .putString("prefix", s.prefix).apply()
    }

    fun saveProduct(p: Product) = viewModelScope.launch {
        db.withTransaction {
            val now = System.currentTimeMillis()
            if (p.id == 0L) {
                val id = dao.addProduct(p)
                if (p.stock != 0) dao.addMoves(listOf(
                    StockMove(ts = now, productId = id, productName = p.name, qty = p.stock, type = "MASUK", trxId = 0, note = "Stok awal")
                ))
            } else {
                val old = products.value.firstOrNull { it.id == p.id }
                dao.updateProduct(p)
                if (old != null && old.stock != p.stock) dao.addMoves(listOf(
                    StockMove(ts = now, productId = p.id, productName = p.name, qty = p.stock - old.stock, type = "KOREKSI", trxId = 0, note = "Ubah stok di Atur Produk")
                ))
            }
        }
    }

    // Barang masuk ke gudang (belanja/kulakan)
    fun stockIn(p: Product, qty: Int, newCost: Long?, note: String) = viewModelScope.launch {
        db.withTransaction {
            dao.changeStock(p.id, qty)
            if (newCost != null && newCost > 0) dao.setCost(p.id, newCost)
            dao.addMoves(listOf(
                StockMove(ts = System.currentTimeMillis(), productId = p.id, productName = p.name, qty = qty, type = "MASUK", trxId = 0, note = note.ifBlank { "Barang masuk" })
            ))
        }
    }

    // Koreksi / stok opname: samakan stok dengan hitungan fisik
    fun adjustStock(p: Product, actual: Int, note: String) = viewModelScope.launch {
        val diff = actual - p.stock
        if (diff == 0) return@launch
        db.withTransaction {
            dao.changeStock(p.id, diff)
            dao.addMoves(listOf(
                StockMove(ts = System.currentTimeMillis(), productId = p.id, productName = p.name, qty = diff, type = "KOREKSI", trxId = 0, note = note.ifBlank { "Koreksi stok" })
            ))
        }
    }

    fun removeProduct(p: Product) = viewModelScope.launch { dao.deleteProduct(p) }

    fun sell(lines: List<Item>) = viewModelScope.launch {
        val total = lines.sumOf { it.price * it.qty }
        val cost = lines.sumOf { it.cost * it.qty }
        val title = lines.joinToString(", ") { it.name + " x" + it.qty }
        db.withTransaction {
            val now = System.currentTimeMillis()
            val id = dao.addTrx(Trx(ts = now, isSale = true, total = total, cost = cost, title = title, note = ""))
            dao.addItems(lines.map { it.copy(trxId = id) })
            // barang keluar: kurangi stok gudang + catat riwayat
            lines.filter { it.productId > 0 }.forEach { dao.changeStock(it.productId, -it.qty) }
            dao.addMoves(lines.filter { it.productId > 0 }.map {
                StockMove(ts = now, productId = it.productId, productName = it.name, qty = -it.qty, type = "KELUAR", trxId = id, note = "Nota " + invoiceNo(shop.prefix, id))
            })
        }
    }

    fun expense(title: String, amount: Long, note: String) = viewModelScope.launch {
        dao.addTrx(Trx(ts = System.currentTimeMillis(), isSale = false, total = amount, cost = 0, title = title, note = note))
    }

    fun remove(t: Trx, its: List<Item>) = viewModelScope.launch {
        db.withTransaction {
            its.forEach { if (it.productId > 0) dao.changeStock(it.productId, it.qty) }
            dao.deleteMoves(t.id)
            dao.deleteItems(t.id)
            dao.deleteTrx(t)
        }
    }
}

enum class MenuTab(val label: String) {
    PENJUALAN("Penjualan"), PENGELUARAN("Pengeluaran"), GUDANG("Gudang"), SETTING("Setting")
}

enum class Ov { SALE, PRODUCTS, REPORT }

// Ikon dompet (Material "AccountBalanceWallet") untuk tab Pengeluaran
val WalletIcon: ImageVector = ImageVector.Builder(
    name = "Wallet", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
).addPath(
    pathData = PathParser().parsePathString(
        "M21,18v1c0,1.1 -0.9,2 -2,2H5c-1.11,0 -2,-0.9 -2,-2V5c0,-1.1 0.89,-2 2,-2h14c1.1,0 2,0.9 2,2v1h-9c-1.11,0 -2,0.9 -2,2v8c0,1.1 0.89,2 2,2h9zM12,16h10V8H12v8zM16,13.5c-0.83,0 -1.5,-0.67 -1.5,-1.5s0.67,-1.5 1.5,-1.5 1.5,0.67 1.5,1.5 -0.67,1.5 -1.5,1.5z"
    ).toNodes(),
    fill = SolidColor(Color.Black)
).build()

fun tabIcon(t: MenuTab): ImageVector = when (t) {
    MenuTab.PENJUALAN -> Icons.Filled.ShoppingCart
    MenuTab.PENGELUARAN -> WalletIcon
    MenuTab.GUDANG -> Icons.Filled.Home
    MenuTab.SETTING -> Icons.Filled.Settings
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.statusBarColor = Cream.toArgb()
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Green)) { Root() }
        }
    }
}

@Composable
fun Root(vm: VM = viewModel()) {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(MenuTab.PENJUALAN) }
    var ov by remember { mutableStateOf<Ov?>(null) }
    // pinMode: null = otomatis (buat PIN / masukkan PIN), atau old/new/confirm/disable dari Setting
    var pinMode by remember { mutableStateOf<String?>(null) }
    var tmp by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }

    val mode = pinMode ?: when {
        !vm.hasPin -> "new"
        vm.lockOn && !vm.unlocked -> "enter"
        else -> null
    }

    if (mode == null) {
        MainApp(
            vm, tab, { tab = it }, ov, { ov = it },
            onChangePin = { err = ""; pinMode = "old" },
            onToggleLock = { on -> if (on) vm.setLock(true) else { err = ""; pinMode = "disable" } }
        )
    } else {
        val setup = !vm.hasPin
        BackHandler(enabled = pinMode != null && vm.hasPin) { pinMode = null; err = "" }
        val (title, sub) = when (mode) {
            "new" -> if (setup) "Buat PIN" to "Pilih $PIN_LEN angka untuk mengunci aplikasi.\nJika PIN lupa, aplikasi harus dipasang ulang dan data hilang."
                     else "PIN baru" to "Masukkan $PIN_LEN angka PIN baru."
            "confirm" -> "Ulangi PIN" to "Masukkan PIN yang sama sekali lagi."
            "old" -> "PIN lama" to "Masukkan PIN saat ini."
            "disable" -> "Matikan kunci" to "Masukkan PIN untuk mematikan kunci aplikasi."
            else -> "Masukkan PIN" to vm.shop.name
        }
        PinScreen(title, sub, err) { p ->
            when (mode) {
                "new" -> { tmp = p; err = ""; pinMode = "confirm" }
                "confirm" -> if (p == tmp) {
                    vm.setPin(p); pinMode = null; err = ""
                    Toast.makeText(ctx, "PIN tersimpan", Toast.LENGTH_SHORT).show()
                } else { err = "PIN tidak sama, coba lagi"; pinMode = "new" }
                "old" -> if (vm.checkPin(p)) { err = ""; pinMode = "new" } else err = "PIN salah"
                "disable" -> if (vm.checkPin(p)) { vm.setLock(false); pinMode = null; err = "" } else err = "PIN salah"
                else -> if (vm.checkPin(p)) { vm.unlocked = true; err = "" } else err = "PIN salah"
            }
            Unit
        }
    }
}

@Composable
fun PinScreen(title: String, subtitle: String, error: String, onDone: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫")
    val dotColor = if (error.isNotEmpty()) Red else Green

    Column(Modifier.fillMaxSize().background(Cream), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(64.dp))
        Box(Modifier.size(74.dp).background(Green, CircleShape), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(74.dp))
        }
        Text(title, fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 16.dp))
        Text(subtitle, color = Color.Gray, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(30.dp, 6.dp))
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(PIN_LEN) { i ->
                Box(
                    Modifier.size(16.dp)
                        .background(if (i < pin.length) dotColor else Color.Transparent, CircleShape)
                        .border(2.dp, dotColor, CircleShape)
                )
            }
        }
        Text(error, color = Red, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp).height(18.dp))
        Spacer(Modifier.weight(1f))
        for (r in 0..3) {
            Row(Modifier.padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                for (c in 0..2) {
                    val k = keys[r * 3 + c]
                    if (k.isEmpty()) Spacer(Modifier.size(64.dp)) else Surface(
                        shape = CircleShape, color = Color.White, shadowElevation = 2.dp,
                        modifier = Modifier.size(64.dp).clickable {
                            if (k == "⌫") pin = pin.dropLast(1)
                            else if (pin.length < PIN_LEN) {
                                pin += k
                                if (pin.length == PIN_LEN) { val done = pin; pin = ""; onDone(done) }
                            }
                        }
                    ) { Box(contentAlignment = Alignment.Center) { Text(k, fontSize = 24.sp) } }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun MainApp(
    vm: VM, tab: MenuTab, onTab: (MenuTab) -> Unit, ov: Ov?, onOv: (Ov?) -> Unit,
    onChangePin: () -> Unit, onToggleLock: (Boolean) -> Unit
) {
    var showExpense by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Trx?>(null) }
    BackHandler(enabled = ov != null) { onOv(null) }
    BackHandler(enabled = ov == null && tab != MenuTab.PENJUALAN) { onTab(MenuTab.PENJUALAN) }

    when (ov) {
        Ov.SALE -> SaleScreen(vm) { onOv(null) }
        Ov.PRODUCTS -> ProductScreen(vm) { onOv(null) }
        Ov.REPORT -> ReportScreen(vm) { onOv(null) }
        null -> Column(Modifier.fillMaxSize().background(Cream)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    MenuTab.PENJUALAN -> PenjualanTab(vm, { onOv(Ov.SALE) }, { detail = it })
                    MenuTab.PENGELUARAN -> PengeluaranTab(vm, { showExpense = true }, { detail = it })
                    MenuTab.GUDANG -> GudangScreen(vm) { onOv(Ov.PRODUCTS) }
                    MenuTab.SETTING -> SettingsScreen(vm, { onOv(Ov.REPORT) }, { onOv(Ov.PRODUCTS) }, onChangePin, onToggleLock)
                }
            }
            BottomBar(tab, onTab)
        }
    }
    if (showExpense) ExpenseDialog({ showExpense = false }) { title, amt, note ->
        vm.expense(title, amt, note); showExpense = false
    }
    detail?.let { DetailDialog(vm, it) { detail = null } }
}

@Composable
fun BottomBar(tab: MenuTab, onTab: (MenuTab) -> Unit) {
    NavigationBar(containerColor = Color.White) {
        MenuTab.values().forEach { t ->
            NavigationBarItem(
                selected = tab == t, onClick = { onTab(t) },
                icon = { Icon(tabIcon(t), contentDescription = t.label) },
                label = { Text(t.label, fontSize = 11.sp, maxLines = 1) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = Green, selectedTextColor = Green,
                    indicatorColor = Color(0xFFD4EFDF),
                    unselectedIconColor = Color(0xFF666666), unselectedTextColor = Color(0xFF666666)
                )
            )
        }
    }
}

fun inPeriod(ts: Long, p: Int): Boolean {
    if (p == 2) return true
    val d = dateOf(ts)
    val now = LocalDate.now()
    return if (p == 0) d == now else YearMonth.from(d) == YearMonth.from(now)
}

@Composable
fun GreenBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Green).padding(horizontal = 4.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(onClick = onBack) { Text("←", color = Color.White, fontSize = 22.sp) }
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

// ---------------------------------------------------------------- TAB PENJUALAN & PENGELUARAN

@Composable
fun TabHeader(title: String, right: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp, 16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        right()
    }
}

@Composable
fun PeriodPicker(period: Int, onChange: (Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val names = listOf("Hari ini", "Bulan ini", "Semua")
    Box {
        Surface(
            shape = RoundedCornerShape(8.dp), color = Color.White,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFCDBBA5)),
            modifier = Modifier.clickable { menu = true }
        ) { Text(names[period] + " ▾", fontSize = 12.sp, modifier = Modifier.padding(10.dp, 6.dp)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            names.forEachIndexed { i, n -> DropdownMenuItem(text = { Text(n) }, onClick = { onChange(i); menu = false }) }
        }
    }
}

@Composable
fun BigButton(text: String, color: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick, shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color),
        modifier = Modifier.fillMaxWidth().padding(14.dp, 8.dp).height(48.dp)
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

@Composable
fun TrxRow(t: Trx, onOpen: (Trx) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(t) }.padding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(timeStr(t.ts), color = Color.Gray, fontSize = 11.sp)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                (if (t.isSale) "+" else "-") + rp(t.total),
                color = if (t.isSale) Green else Red, fontWeight = FontWeight.Bold
            )
            if (t.isSale) Text("Modal: " + rp(t.cost), color = Red, fontSize = 10.sp)
        }
    }
    HorizontalDivider(color = Color(0xFFF0E6D8))
}

@Composable
fun PenjualanTab(vm: VM, onNew: () -> Unit, onOpen: (Trx) -> Unit) {
    val trxs by vm.trxs.collectAsState()
    var period by remember { mutableIntStateOf(0) }
    val list = trxs.filter { inPeriod(it.ts, period) }
    val sales = list.filter { it.isSale }
    val total = sales.sumOf { it.total }
    val modal = sales.sumOf { it.cost }
    val biaya = list.filter { !it.isSale }.sumOf { it.total }
    val untung = total - modal - biaya
    val periodWord = listOf("hari ini", "bulan ini", "semua waktu")[period]

    Column(Modifier.fillMaxSize().background(Cream)) {
        TabHeader("Penjualan") { PeriodPicker(period) { period = it } }
        Card(
            Modifier.fillMaxWidth().padding(14.dp, 8.dp), shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Keuntungan " + periodWord, color = Color.Gray, fontSize = 12.sp)
                Text(rp(untung), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = if (untung < 0) Red else Color.Black)
                Row(Modifier.padding(top = 10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Penjualan", color = Color.Gray, fontSize = 11.sp)
                        Text(rp(total), color = Green, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Modal + biaya", color = Color.Gray, fontSize = 11.sp)
                        Text(rp(modal + biaya), color = Red, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        BigButton("＋ PENJUALAN BARU", Green, onNew)
        Text("Transaksi penjualan", fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp, 4.dp))
        val rows = sales
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Text("Belum ada penjualan.\nKetuk PENJUALAN BARU untuk mulai.", color = Color.Gray)
            }
        } else LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.id }) { TrxRow(it, onOpen) }
        }
    }
}

@Composable
fun PengeluaranTab(vm: VM, onNew: () -> Unit, onOpen: (Trx) -> Unit) {
    val trxs by vm.trxs.collectAsState()
    var period by remember { mutableIntStateOf(1) }
    val rows = trxs.filter { !it.isSale && inPeriod(it.ts, period) }
    val total = rows.sumOf { it.total }
    val cats = rows.groupBy { it.title }.mapValues { e -> e.value.sumOf { it.total } }
        .toList().sortedByDescending { it.second }.take(3)
    val periodWord = listOf("hari ini", "bulan ini", "semua waktu")[period]

    Column(Modifier.fillMaxSize().background(Cream)) {
        TabHeader("Pengeluaran") { PeriodPicker(period) { period = it } }
        Card(
            Modifier.fillMaxWidth().padding(14.dp, 8.dp), shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Total biaya " + periodWord, color = Color.Gray, fontSize = 12.sp)
                Text(rp(total), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Red)
                if (cats.isNotEmpty()) Text(
                    cats.joinToString(" · ") { it.first + " " + rp(it.second) },
                    color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
        BigButton("＋ PENGELUARAN BARU", Red, onNew)
        Text("Riwayat pengeluaran", fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp, 4.dp))
        if (rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Text("Belum ada pengeluaran.", color = Color.Gray)
            }
        } else LazyColumn(Modifier.weight(1f)) {
            items(rows, key = { it.id }) { TrxRow(it, onOpen) }
        }
    }
}

// ---------------------------------------------------------------- PENJUALAN

@Composable
fun SaleScreen(vm: VM, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val products by vm.products.collectAsState()
    var q by remember { mutableStateOf("") }
    val cart = remember { mutableStateMapOf<Long, Int>() }
    val manual = remember { mutableStateListOf<Item>() }
    var showManual by remember { mutableStateOf(false) }

    val shown = products.filter { it.name.contains(q, ignoreCase = true) }
    val lines = products.filter { (cart[it.id] ?: 0) > 0 }
        .map { Item(trxId = 0, productId = it.id, name = it.name, qty = cart[it.id] ?: 1, price = it.price, cost = it.cost) } + manual
    val total = lines.sumOf { it.price * it.qty }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        GreenBar("Penjualan", onClose)
        OutlinedTextField(
            value = q, onValueChange = { q = it }, singleLine = true,
            placeholder = { Text("Cari produk") },
            modifier = Modifier.fillMaxWidth().padding(12.dp, 8.dp)
        )
        LazyColumn(Modifier.weight(1f)) {
            if (products.isEmpty()) item {
                Text(
                    "Belum ada produk. Tambahkan lewat tombol Produk di beranda, atau pakai \"Item lain\" di bawah.",
                    color = Color.Gray, modifier = Modifier.padding(16.dp)
                )
            }
            items(shown, key = { it.id }) { p ->
                val n = cart[p.id] ?: 0
                Row(Modifier.fillMaxWidth().padding(14.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.Medium)
                        Text(
                            rp(p.price) + " · stok gudang " + p.stock + if (n > p.stock) " (kurang!)" else "",
                            color = if (n > p.stock) Red else Color.Gray, fontSize = 12.sp
                        )
                    }
                    if (n > 0) {
                        OutlinedButton(
                            onClick = { if (n <= 1) cart.remove(p.id) else cart[p.id] = n - 1 },
                            contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)
                        ) { Text("−") }
                        Text(n.toString(), fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp))
                    }
                    Button(
                        onClick = { cart[p.id] = n + 1 },
                        contentPadding = PaddingValues(0.dp), modifier = Modifier.size(36.dp)
                    ) { Text("+") }
                }
                HorizontalDivider()
            }
            items(manual.toList()) { m ->
                Row(Modifier.fillMaxWidth().padding(14.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name + " (manual)", fontWeight = FontWeight.Medium)
                        Text(m.qty.toString() + " x " + rp(m.price), color = Color.Gray, fontSize = 12.sp)
                    }
                    TextButton(onClick = { manual.remove(m) }) { Text("Hapus", color = Red) }
                }
                HorizontalDivider()
            }
            item { TextButton(onClick = { showManual = true }, modifier = Modifier.padding(8.dp)) { Text("＋ Item lain (tanpa produk)") } }
        }
        Column(Modifier.fillMaxWidth().background(BgGray).padding(12.dp)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text("Total (" + lines.sumOf { it.qty } + " barang)", modifier = Modifier.weight(1f))
                Text(rp(total), fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Button(
                enabled = lines.isNotEmpty(),
                onClick = {
                    vm.sell(lines)
                    Toast.makeText(ctx, "Penjualan tersimpan", Toast.LENGTH_SHORT).show()
                    onClose()
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green)
            ) { Text("SIMPAN PENJUALAN", fontWeight = FontWeight.Bold) }
        }
    }

    if (showManual) {
        var name by remember { mutableStateOf("") }
        var price by remember { mutableStateOf("") }
        var cost by remember { mutableStateOf("") }
        var qty by remember { mutableStateOf("1") }
        val ok = name.isNotBlank() && (price.toLongOrNull() ?: 0L) > 0L && (qty.toIntOrNull() ?: 0) > 0
        AlertDialog(
            onDismissRequest = { showManual = false },
            title = { Text("Item lain") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nama barang") }, singleLine = true)
                    OutlinedTextField(
                        value = price, onValueChange = { price = it.filter(Char::isDigit).take(10) },
                        label = { Text("Harga jual") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = cost, onValueChange = { cost = it.filter(Char::isDigit).take(10) },
                        label = { Text("Harga modal (opsional)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = qty, onValueChange = { qty = it.filter(Char::isDigit).take(4) },
                        label = { Text("Jumlah") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = ok, onClick = {
                    manual.add(Item(trxId = 0, productId = 0, name = name.trim(), qty = qty.toInt(), price = price.toLong(), cost = cost.toLongOrNull() ?: 0L))
                    showManual = false
                }) { Text("Tambah") }
            },
            dismissButton = { TextButton(onClick = { showManual = false }) { Text("Batal") } }
        )
    }
}

// ---------------------------------------------------------------- PENGELUARAN

@Composable
fun ExpenseDialog(onDismiss: () -> Unit, onSave: (String, Long, String) -> Unit) {
    var cat by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val ok = (amount.toLongOrNull() ?: 0L) > 0L
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pengeluaran baru") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = amount, onValueChange = { amount = it.filter(Char::isDigit).take(12) },
                    label = { Text("Jumlah (Rp)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )
                OutlinedTextField(value = cat, onValueChange = { cat = it }, label = { Text("Kategori") }, singleLine = true)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    expenseCats.forEach { s -> AssistChip(onClick = { cat = s }, label = { Text(s) }) }
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Catatan (opsional)") })
                Text(
                    "Untuk biaya di luar modal barang (listrik, sewa, gaji, dll). Modal barang sudah dihitung otomatis dari penjualan.",
                    color = Color.Gray, fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onSave(cat.trim().ifBlank { "Lainnya" }, amount.toLong(), note.trim()) }) { Text("Simpan") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } }
    )
}

// ---------------------------------------------------------------- STRUK / DETAIL

@Composable
fun DetailDialog(vm: VM, t: Trx, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val all by vm.items.collectAsState()
    val its = all.filter { it.trxId == t.id }
    var ask by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (t.isSale) "Struk Penjualan" else "Pengeluaran") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(vm.shop.name, fontWeight = FontWeight.Bold)
                if (vm.shop.address.isNotBlank()) Text(vm.shop.address, color = Color.Gray, fontSize = 12.sp)
                if (vm.shop.phone.isNotBlank()) Text("Telp/WA: " + vm.shop.phone, color = Color.Gray, fontSize = 12.sp)
                if (t.isSale) Text("No: " + invoiceNo(vm.shop.prefix, t.id), fontSize = 12.sp)
                Text(fullDate(t.ts), fontSize = 12.sp, fontWeight = FontWeight.Medium)
                Text("Jam " + clock(t.ts), color = Color.Gray, fontSize = 12.sp)
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                if (t.isSale) {
                    its.forEach { i ->
                        Text(i.name, fontWeight = FontWeight.Medium)
                        Row(Modifier.fillMaxWidth()) {
                            Text(i.qty.toString() + " x " + rp(i.price), color = Color.Gray, modifier = Modifier.weight(1f))
                            Text(rp(i.qty * i.price))
                        }
                    }
                } else {
                    Text(t.title, fontWeight = FontWeight.Medium)
                    if (t.note.isNotBlank()) Text(t.note, color = Color.Gray)
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text("Total", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(rp(t.total), fontWeight = FontWeight.Bold)
                }
                if (t.isSale) Text("Modal " + rp(t.cost) + " · Untung " + rp(t.total - t.cost), color = Color.Gray, fontSize = 11.sp)
                if (t.isSale && vm.shop.footer.isNotBlank())
                    Text(vm.shop.footer, color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = {
            Row {
                if (t.isSale) TextButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, receiptText(vm.shop, t, its))
                    }
                    ctx.startActivity(Intent.createChooser(i, "Bagikan struk"))
                }) { Text("Bagikan") }
                TextButton(onClick = onDismiss) { Text("Tutup") }
            }
        },
        dismissButton = { TextButton(onClick = { ask = true }) { Text("Hapus", color = Red) } }
    )
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Hapus transaksi?") },
        text = { Text("Stok barang akan dikembalikan.") },
        confirmButton = { TextButton(onClick = { vm.remove(t, its); ask = false; onDismiss() }) { Text("Hapus", color = Red) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Batal") } }
    )
}

// ---------------------------------------------------------------- PRODUK

@Composable
fun ProductScreen(vm: VM, onClose: () -> Unit) {
    val products by vm.products.collectAsState()
    var q by remember { mutableStateOf("") }
    var edit by remember { mutableStateOf<Product?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val shown = products.filter { it.name.contains(q, ignoreCase = true) }

    Column(Modifier.fillMaxSize().background(Color.White)) {
        GreenBar("Atur Produk", onClose)
        OutlinedTextField(
            value = q, onValueChange = { q = it }, singleLine = true,
            placeholder = { Text("Cari produk") },
            modifier = Modifier.fillMaxWidth().padding(12.dp, 8.dp)
        )
        if (products.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                Text("Belum ada produk.\nKetuk + PRODUK BARU.", color = Color.Gray)
            }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { p ->
                    Row(Modifier.fillMaxWidth().clickable { edit = p }.padding(14.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.Medium)
                            Text("Stok: " + p.stock, color = if (p.stock <= 0) Red else Color.Gray, fontSize = 12.sp)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(rp(p.price), color = Green, fontWeight = FontWeight.Bold)
                            Text("Modal: " + rp(p.cost), color = Color.Gray, fontSize = 11.sp)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        Button(
            onClick = { isNew = true },
            modifier = Modifier.fillMaxWidth().padding(12.dp).height(48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Green)
        ) { Text("＋ PRODUK BARU", fontWeight = FontWeight.Bold) }
    }

    if (isNew || edit != null) {
        val cur = edit
        var name by remember { mutableStateOf(cur?.name ?: "") }
        var price by remember { mutableStateOf(cur?.price?.toString() ?: "") }
        var cost by remember { mutableStateOf(cur?.cost?.toString() ?: "") }
        var stock by remember { mutableStateOf(cur?.stock?.toString() ?: "0") }
        val close = { isNew = false; edit = null }
        AlertDialog(
            onDismissRequest = { close() },
            title = { Text(if (cur == null) "Produk baru" else "Ubah produk") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Nama produk") }, singleLine = true)
                    OutlinedTextField(
                        value = price, onValueChange = { price = it.filter(Char::isDigit).take(10) },
                        label = { Text("Harga jual") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = cost, onValueChange = { cost = it.filter(Char::isDigit).take(10) },
                        label = { Text("Harga modal") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = stock, onValueChange = { stock = it.filter(Char::isDigit).take(6) },
                        label = { Text("Stok") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && (price.toLongOrNull() ?: 0L) > 0L, onClick = {
                    vm.saveProduct(Product(
                        id = cur?.id ?: 0L, name = name.trim(), price = price.toLong(),
                        cost = cost.toLongOrNull() ?: 0L, stock = stock.toIntOrNull() ?: 0
                    ))
                    close()
                }) { Text("Simpan") }
            },
            dismissButton = {
                Row {
                    if (cur != null) TextButton(onClick = { vm.removeProduct(cur); close() }) { Text("Hapus", color = Red) }
                    TextButton(onClick = { close() }) { Text("Batal") }
                }
            }
        )
    }
}

// ---------------------------------------------------------------- GUDANG

@Composable
fun GudangScreen(vm: VM, onProducts: () -> Unit) {
    val products by vm.products.collectAsState()
    val moves by vm.moves.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    var masuk by remember { mutableStateOf<Product?>(null) }
    var opname by remember { mutableStateOf<Product?>(null) }

    val shown = products.filter { it.name.contains(q, ignoreCase = true) }
    val totalUnit = products.sumOf { it.stock.coerceAtLeast(0) }
    val nilai = products.sumOf { it.cost * it.stock.coerceAtLeast(0) }
    val habis = products.count { it.stock <= 0 }
    val tipis = products.count { it.stock in 1..LOW_STOCK }

    Column(Modifier.fillMaxSize().background(Cream)) {
        TabHeader("Gudang") {
            OutlinedButton(onClick = onProducts, contentPadding = PaddingValues(12.dp, 0.dp)) { Text("Atur Produk", fontSize = 12.sp) }
        }
        Card(
            Modifier.fillMaxWidth().padding(14.dp, 8.dp), shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Column(Modifier.padding(14.dp)) {
                Text("Nilai stok (modal)", color = Color.Gray, fontSize = 12.sp)
                Text(rp(nilai), fontWeight = FontWeight.Bold, fontSize = 22.sp)
                Row(Modifier.padding(top = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Total barang", color = Color.Gray, fontSize = 11.sp)
                        Text(totalUnit.toString() + " unit / " + products.size + " jenis", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Perlu diisi", color = Color.Gray, fontSize = 11.sp)
                        Text(habis.toString() + " habis · " + tipis + " menipis", color = if (habis + tipis > 0) Red else Color.Black, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Stok") })
            FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Riwayat keluar/masuk") })
        }
        if (tab == 0) {
            OutlinedTextField(
                value = q, onValueChange = { q = it }, singleLine = true,
                placeholder = { Text("Cari barang di gudang") },
                modifier = Modifier.fillMaxWidth().padding(12.dp, 8.dp)
            )
            if (products.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    Text("Belum ada produk.\nTambahkan lewat tombol Produk di beranda.", color = Color.Gray)
                }
            } else LazyColumn(Modifier.weight(1f)) {
                items(shown, key = { it.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().clickable { opname = p }.padding(14.dp, 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, fontWeight = FontWeight.Medium)
                            Text("Modal " + rp(p.cost) + " · jual " + rp(p.price), color = Color.Gray, fontSize = 11.sp)
                        }
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 10.dp)) {
                            Text(
                                p.stock.toString(), fontWeight = FontWeight.Bold, fontSize = 18.sp,
                                color = if (p.stock <= 0) Red else if (p.stock <= LOW_STOCK) Color(0xFFEF6C00) else Color.Black
                            )
                            Text(if (p.stock <= 0) "habis" else if (p.stock <= LOW_STOCK) "menipis" else "tersedia", color = Color.Gray, fontSize = 10.sp)
                        }
                        OutlinedButton(onClick = { masuk = p }, contentPadding = PaddingValues(10.dp, 0.dp)) { Text("＋ Masuk", fontSize = 12.sp) }
                    }
                    HorizontalDivider()
                }
            }
            Text(
                "Barang keluar otomatis mengurangi stok saat penjualan disimpan. Ketuk barang untuk koreksi stok (stok opname).",
                color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(12.dp)
            )
        } else {
            if (moves.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                    Text("Belum ada pergerakan barang.", color = Color.Gray)
                }
            } else LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
                items(moves, key = { it.id }) { m ->
                    Row(Modifier.fillMaxWidth().padding(14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.productName, fontWeight = FontWeight.Medium)
                            Text(
                                (when (m.type) { "MASUK" -> "Barang masuk"; "KELUAR" -> "Barang keluar"; else -> "Koreksi stok" }) + " · " + m.note,
                                color = Color.Gray, fontSize = 11.sp
                            )
                            Text(fullDate(m.ts) + " · " + clock(m.ts), color = Color.Gray, fontSize = 11.sp)
                        }
                        Text(
                            (if (m.qty > 0) "+" else "") + m.qty, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                            color = if (m.qty > 0) Green else Red
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    masuk?.let { p ->
        var qty by remember { mutableStateOf("") }
        var cost by remember { mutableStateOf("") }
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { masuk = null },
            title = { Text("Barang masuk: " + p.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Stok sekarang: " + p.stock, color = Color.Gray, fontSize = 12.sp)
                    OutlinedTextField(
                        value = qty, onValueChange = { qty = it.filter(Char::isDigit).take(6) },
                        label = { Text("Jumlah masuk") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(
                        value = cost, onValueChange = { cost = it.filter(Char::isDigit).take(10) },
                        label = { Text("Harga modal baru (opsional)") }, singleLine = true,
                        placeholder = { Text("sekarang " + rp(p.cost)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Catatan, mis. nama supplier") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = (qty.toIntOrNull() ?: 0) > 0, onClick = {
                    vm.stockIn(p, qty.toInt(), cost.toLongOrNull(), note.trim()); masuk = null
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { masuk = null }) { Text("Batal") } }
        )
    }

    opname?.let { p ->
        var actual by remember { mutableStateOf(p.stock.toString()) }
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { opname = null },
            title = { Text("Koreksi stok: " + p.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Di aplikasi: " + p.stock + ". Isi sesuai hitungan fisik di gudang.", color = Color.Gray, fontSize = 12.sp)
                    OutlinedTextField(
                        value = actual, onValueChange = { actual = it.filter(Char::isDigit).take(6) },
                        label = { Text("Stok sebenarnya") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Alasan (opsional)") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(enabled = actual.toIntOrNull() != null, onClick = {
                    vm.adjustStock(p, actual.toInt(), note.trim()); opname = null
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { opname = null }) { Text("Batal") } }
        )
    }
}

// ---------------------------------------------------------------- LAPORAN

@Composable
fun ReportScreen(vm: VM, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val trxs by vm.trxs.collectAsState()
    val allItems by vm.items.collectAsState()
    var monthly by remember { mutableStateOf(false) }
    var ref by remember { mutableStateOf(LocalDate.now()) }

    val list = trxs.filter {
        val d = dateOf(it.ts)
        if (monthly) YearMonth.from(d) == YearMonth.from(ref) else d == ref
    }
    val label = if (monthly) ref.month.getDisplayName(TextStyle.FULL, idLocale) + " " + ref.year else ref.toString()
    val sales = list.filter { it.isSale }.sumOf { it.total }
    val modal = list.filter { it.isSale }.sumOf { it.cost }
    val biaya = list.filter { !it.isSale }.sumOf { it.total }
    val untung = sales - modal - biaya

    val saleIds = list.filter { it.isSale }.map { it.id }.toSet()
    val top = allItems.filter { it.trxId in saleIds }
        .groupBy { it.name }
        .mapValues { e -> e.value.sumOf { it.qty } }
        .toList().sortedByDescending { it.second }.take(5)
    val byCat = list.filter { !it.isSale }.groupBy { it.title }
        .mapValues { e -> e.value.sumOf { it.total } }
        .toList().sortedByDescending { it.second }

    val summary = listOf(
        "Penjualan: " + rp(sales), "Modal barang: " + rp(modal),
        "Biaya lain: " + rp(biaya), "Keuntungan: " + rp(untung)
    )
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let {
            ctx.contentResolver.openOutputStream(it)?.use { o -> o.write(buildCsv(list).toByteArray()) }
            Toast.makeText(ctx, "CSV tersimpan", Toast.LENGTH_SHORT).show()
        }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        uri?.let {
            ctx.contentResolver.openOutputStream(it)?.use { o -> buildPdf(vm.storeName + " - Laporan " + label, summary, list, o) }
            Toast.makeText(ctx, "PDF tersimpan", Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize().background(BgGray)) {
        GreenBar("Laporan", onClose)
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !monthly, onClick = { monthly = false }, label = { Text("Harian") })
                FilterChip(selected = monthly, onClick = { monthly = true }, label = { Text("Bulanan") })
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { ref = if (monthly) ref.minusMonths(1) else ref.minusDays(1) }) { Text("◀") }
                Text(label, fontWeight = FontWeight.Bold)
                TextButton(onClick = { ref = if (monthly) ref.plusMonths(1) else ref.plusDays(1) }) { Text("▶") }
            }
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Penjualan: " + rp(sales), color = Green)
                    Text("Modal barang: " + rp(modal), color = Red)
                    Text("Biaya lain: " + rp(biaya), color = Red)
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text("Keuntungan: " + rp(untung), fontWeight = FontWeight.Bold, fontSize = 18.sp, color = if (untung < 0) Red else Color.Black)
                    Text(list.size.toString() + " transaksi", color = Color.Gray, fontSize = 12.sp)
                }
            }
            if (top.isNotEmpty()) {
                Text("Barang terlaris", fontWeight = FontWeight.Bold)
                top.forEach { (n, q) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(n, modifier = Modifier.weight(1f)); Text(q.toString() + " terjual")
                    }
                }
            }
            if (byCat.isNotEmpty()) {
                Text("Biaya per kategori", fontWeight = FontWeight.Bold)
                byCat.forEach { (n, v) ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(n); Text(rp(v), color = Red)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = list.isNotEmpty(), onClick = { csv.launch("laporan-$label.csv") }) { Text("Ekspor CSV") }
                Button(enabled = list.isNotEmpty(), onClick = { pdf.launch("laporan-$label.pdf") }) { Text("Ekspor PDF") }
            }
        }
    }
}

// ---------------------------------------------------------------- PENGATURAN

@Composable
fun SettingsScreen(
    vm: VM, onReport: () -> Unit, onProducts: () -> Unit,
    onChangePin: () -> Unit, onToggleLock: (Boolean) -> Unit
) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(vm.shop.name) }
    var addr by remember { mutableStateOf(vm.shop.address) }
    var phone by remember { mutableStateOf(vm.shop.phone) }
    var footer by remember { mutableStateOf(vm.shop.footer) }
    var prefix by remember { mutableStateOf(vm.shop.prefix) }

    Column(Modifier.fillMaxSize().background(Cream)) {
        TabHeader("Setting")
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column {
                    listOf("Laporan harian / bulanan" to onReport, "Atur Produk" to onProducts, "Ekspor CSV / PDF" to onReport)
                        .forEachIndexed { i, (label, go) ->
                            Row(Modifier.fillMaxWidth().clickable { go() }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(label, modifier = Modifier.weight(1f))
                                Text("›", color = Color.Gray, fontSize = 20.sp)
                            }
                            if (i < 2) HorizontalDivider(color = Color(0xFFF0E6D8))
                        }
                }
            }
            Text("Keamanan", fontWeight = FontWeight.Bold)
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { onChangePin() }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Ubah PIN", modifier = Modifier.weight(1f))
                        Text("›", color = Color.Gray, fontSize = 20.sp)
                    }
                    HorizontalDivider(color = Color(0xFFF0E6D8))
                    Row(Modifier.fillMaxWidth().padding(16.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Kunci aplikasi (PIN)", modifier = Modifier.weight(1f))
                        Switch(checked = vm.lockOn, onCheckedChange = onToggleLock)
                    }
                }
            }
            Text(
                "Jika PIN lupa, aplikasi harus dipasang ulang dan data di HP ikut hilang. Catat PIN Anda di tempat aman.",
                color = Color.Gray, fontSize = 12.sp
            )
            Text("Identitas toko", fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = name, onValueChange = { name = it }, label = { Text("Nama toko") },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = addr, onValueChange = { addr = it }, label = { Text("Alamat") },
                minLines = 2, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = phone, onValueChange = { phone = it }, label = { Text("No. telepon / WhatsApp") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
            )
            Text("Struk / nota", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            OutlinedTextField(
                value = prefix, onValueChange = { prefix = it.take(8) }, label = { Text("Awalan nomor nota") },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = footer, onValueChange = { footer = it }, label = { Text("Pesan di bawah struk") },
                minLines = 2, modifier = Modifier.fillMaxWidth()
            )
            Text("Pratinjau struk", color = Color.Gray, fontSize = 12.sp)
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color.White)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(name.ifBlank { "Nama toko" }, fontWeight = FontWeight.Bold)
                    if (addr.isNotBlank()) Text(addr, color = Color.Gray, fontSize = 12.sp)
                    if (phone.isNotBlank()) Text("Telp/WA: " + phone, color = Color.Gray, fontSize = 12.sp)
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Text("No: " + invoiceNo(prefix, 12), fontSize = 12.sp)
                    Text(fullDate(System.currentTimeMillis()), fontSize = 12.sp)
                    Text("Jam " + clock(System.currentTimeMillis()), color = Color.Gray, fontSize = 12.sp)
                    Text("Nota Penjualan", fontSize = 12.sp)
                    Text("Indomie Goreng", fontWeight = FontWeight.Medium)
                    Row(Modifier.fillMaxWidth()) {
                        Text("3 x " + rp(3500), color = Color.Gray, modifier = Modifier.weight(1f))
                        Text(rp(10500))
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text("Total", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(rp(10500), fontWeight = FontWeight.Bold)
                    }
                    if (footer.isNotBlank()) Text(footer, color = Color.Gray, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
            Button(
                onClick = {
                    vm.saveShop(
                        Shop(
                            name = name.trim().ifBlank { "Toko Kelontong" },
                            address = addr.trim(), phone = phone.trim(),
                            footer = footer.trim(), prefix = prefix.trim()
                        )
                    )
                    Toast.makeText(ctx, "Pengaturan tersimpan", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green)
            ) { Text("SIMPAN", fontWeight = FontWeight.Bold) }
        }
    }
}
