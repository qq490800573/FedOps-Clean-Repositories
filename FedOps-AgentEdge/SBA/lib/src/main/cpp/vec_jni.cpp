#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>

extern "C" {
#include "sqlite/sqlite3.h"
}

// TODO: sqlite-vec 소스의 init 함수 이름에 맞춰야 함 (빌드 에러 나면 그 에러 로그로 맞춤)
extern "C" int sqlite3_vec_init(sqlite3* db, char** pzErrMsg, const sqlite3_api_routines* pApi);

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "VSS", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "VSS", __VA_ARGS__)

static sqlite3* g_db = nullptr;

static bool exec_sql(const char* sql) {
    char* err = nullptr;
    int rc = sqlite3_exec(g_db, sql, nullptr, nullptr, &err);
    if (rc != SQLITE_OK) {
        LOGE("sqlite exec failed rc=%d err=%s sql=%s", rc, err ? err : "null", sql);
        sqlite3_free(err);
        return false;
    }
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_llamacppondevice_memory_vss_VecIndex_nativeInit(
        JNIEnv* env, jclass, jstring jPath, jint dim) {

    const char* path = env->GetStringUTFChars(jPath, nullptr);

    if (g_db) {
        sqlite3_close(g_db);
        g_db = nullptr;
    }
    sqlite3_auto_extension((void(*)(void))sqlite3_vec_init);

    int rc = sqlite3_open(path, &g_db);
    env->ReleaseStringUTFChars(jPath, path);

    if (rc != SQLITE_OK || !g_db) {
        LOGE("sqlite_open failed rc=%d", rc);
        return JNI_FALSE;
    }

    std::string sql = "create virtual table if not exists vec_messages using vec0(embedding float[";
    sql += std::to_string(dim);
    sql += "]);";
    if (!exec_sql(sql.c_str())) return JNI_FALSE;

    LOGI("init ok");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_llamacppondevice_memory_vss_VecIndex_nativeUpsert(
        JNIEnv* env, jclass, jlong id, jfloatArray jVec) {

    if (!g_db) return JNI_FALSE;

    jsize n = env->GetArrayLength(jVec);
    std::vector<float> buf(n);
    env->GetFloatArrayRegion(jVec, 0, n, buf.data());

    sqlite3_stmt* stmt = nullptr;
    const char* sql = "insert or replace into vec_messages(rowid, embedding) values (?, ?);";
    if (sqlite3_prepare_v2(g_db, sql, -1, &stmt, nullptr) != SQLITE_OK) return JNI_FALSE;

    sqlite3_bind_int64(stmt, 1, (sqlite3_int64)id);
    sqlite3_bind_blob(stmt, 2, (const void*)buf.data(), (int)(n * sizeof(float)), SQLITE_TRANSIENT);

    int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);

    return (rc == SQLITE_DONE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_example_llamacppondevice_memory_vss_VecIndex_nativeSearch(
        JNIEnv* env, jclass, jfloatArray jVec, jint topK) {

    jlongArray out = env->NewLongArray(0);
    if (!g_db) return out;

    jsize n = env->GetArrayLength(jVec);
    std::vector<float> buf(n);
    env->GetFloatArrayRegion(jVec, 0, n, buf.data());

    sqlite3_stmt* stmt = nullptr;
    const char* sql =
            "select rowid from vec_messages "
            "where embedding match ? "
            "order by distance "
            "limit ?;";

    if (sqlite3_prepare_v2(g_db, sql, -1, &stmt, nullptr) != SQLITE_OK) return out;

    sqlite3_bind_blob(stmt, 1, (const void*)buf.data(), (int)(n * sizeof(float)), SQLITE_TRANSIENT);
    sqlite3_bind_int(stmt, 2, topK);

    std::vector<jlong> ids;
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        ids.push_back((jlong)sqlite3_column_int64(stmt, 0));
    }
    sqlite3_finalize(stmt);

    out = env->NewLongArray((jsize)ids.size());
    env->SetLongArrayRegion(out, 0, (jsize)ids.size(), ids.data());
    return out;
}
