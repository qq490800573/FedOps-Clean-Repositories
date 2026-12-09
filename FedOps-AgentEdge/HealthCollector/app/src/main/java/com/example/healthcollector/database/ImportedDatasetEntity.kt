package com.example.healthcollector.database
import androidx.room.*
@Entity(tableName="imported_dataset_versions")
data class ImportedDatasetEntity(@PrimaryKey val versionId:String,val datasetId:String,val filePath:String,val sha256:String,val sampleCount:Int,val importedAt:String,val schemaJson:String,val sourceType:String,val active:Boolean)
@Entity(tableName="imported_dataset_samples",primaryKeys=["versionId","rowIndex"])
data class ImportedDatasetSampleEntity(val versionId:String,val rowIndex:Int,val valuesJson:String)
@Dao interface ImportedDatasetDao {
 @Query("SELECT DISTINCT datasetId FROM imported_dataset_versions WHERE active = 1 ORDER BY datasetId")
    fun activeDatasetIds(): List<String>

    @Query("SELECT * FROM imported_dataset_versions WHERE datasetId=:id AND active=1 LIMIT 1") fun active(id:String):ImportedDatasetEntity?
 @Query("SELECT * FROM imported_dataset_versions WHERE versionId=:id") fun version(id:String):ImportedDatasetEntity?
 @Query("SELECT COUNT(*) FROM imported_dataset_samples WHERE versionId=:id") fun count(id:String):Int
 @Query("SELECT valuesJson FROM imported_dataset_samples WHERE versionId=:id ORDER BY rowIndex LIMIT 5") fun preview(id:String):List<String>
 @Query("UPDATE imported_dataset_versions SET active=0 WHERE datasetId=:id") fun deactivate(id:String)
 @Insert fun insert(row:ImportedDatasetEntity)
 @Insert fun insertRows(rows:List<ImportedDatasetSampleEntity>)
 @Query("UPDATE imported_dataset_versions SET active=1 WHERE versionId=:id") fun activate(id:String)
}
