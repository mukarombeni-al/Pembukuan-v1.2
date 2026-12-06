package id.pembukuan

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "product")
data class Product(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val price: Long,   // harga jual
    val cost: Long,    // harga modal
    val stock: Int
)

@Entity(tableName = "trx")
data class Trx(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,            // waktu (epoch millis)
    val isSale: Boolean,     // true = penjualan, false = pengeluaran
    val total: Long,
    val cost: Long,          // total modal barang (penjualan saja)
    val title: String,
    val note: String
)

@Entity(tableName = "item")
data class Item(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trxId: Long,
    val productId: Long,     // 0 = item manual
    val name: String,
    val qty: Int,
    val price: Long,
    val cost: Long
)

// Riwayat gudang: + = barang masuk, - = barang keluar (terjual) / koreksi
@Entity(tableName = "stock_move")
data class StockMove(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val productId: Long,
    val productName: String,
    val qty: Int,
    val type: String,        // MASUK, KELUAR, KOREKSI
    val trxId: Long,         // 0 jika bukan dari transaksi
    val note: String
)

@Dao
interface TokoDao {
    @Query("SELECT * FROM product ORDER BY name COLLATE NOCASE")
    fun products(): Flow<List<Product>>

    @Insert suspend fun addProduct(p: Product): Long
    @Update suspend fun updateProduct(p: Product)
    @Delete suspend fun deleteProduct(p: Product)

    @Query("SELECT * FROM trx ORDER BY ts DESC")
    fun trxs(): Flow<List<Trx>>

    @Query("SELECT * FROM item")
    fun items(): Flow<List<Item>>

    @Insert suspend fun addTrx(t: Trx): Long
    @Insert suspend fun addItems(i: List<Item>)
    @Delete suspend fun deleteTrx(t: Trx)

    @Query("DELETE FROM item WHERE trxId = :id")
    suspend fun deleteItems(id: Long)

    @Query("UPDATE product SET stock = stock + :q WHERE id = :id")
    suspend fun changeStock(id: Long, q: Int)

    @Query("UPDATE product SET cost = :c WHERE id = :id")
    suspend fun setCost(id: Long, c: Long)

    @Query("SELECT * FROM stock_move ORDER BY ts DESC, id DESC")
    fun moves(): Flow<List<StockMove>>

    @Insert suspend fun addMoves(m: List<StockMove>)

    @Query("DELETE FROM stock_move WHERE trxId = :id")
    suspend fun deleteMoves(id: Long)
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `stock_move` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`ts` INTEGER NOT NULL, `productId` INTEGER NOT NULL, " +
                "`productName` TEXT NOT NULL, `qty` INTEGER NOT NULL, " +
                "`type` TEXT NOT NULL, `trxId` INTEGER NOT NULL, `note` TEXT NOT NULL)"
        )
    }
}

@Database(entities = [Product::class, Trx::class, Item::class, StockMove::class], version = 2, exportSchema = false)
abstract class AppDb : RoomDatabase() {
    abstract fun dao(): TokoDao

    companion object {
        @Volatile private var inst: AppDb? = null
        fun get(c: Context): AppDb = inst ?: synchronized(this) {
            inst ?: Room.databaseBuilder(c.applicationContext, AppDb::class.java, "toko.db")
                .addMigrations(MIGRATION_1_2)
                .build().also { inst = it }
        }
    }
}
