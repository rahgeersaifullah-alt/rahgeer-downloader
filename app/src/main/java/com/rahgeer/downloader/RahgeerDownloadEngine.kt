package com.rahgeer.downloader

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment

object RahgeerDownloadEngine {

    fun download(
        context: Context,
        rawUrl: String,
        requestedName: String
    ): Long {

        val url = rawUrl.trim()
        val uri = Uri.parse(url)

        require(
            (uri.scheme == "https" || uri.scheme == "http") &&
            !uri.host.isNullOrBlank()
        ) {
            "Invalid download URL"
        }

        val safeName = requestedName
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let {
                if (it.isBlank()) "Rahgeer_Video.mp4" else it
            }

        val manager = context.getSystemService(
            Context.DOWNLOAD_SERVICE
        ) as DownloadManager

        val request = DownloadManager.Request(uri)
            .setTitle(safeName)
            .setDescription("Downloading with RAHGEER")
            .setNotificationVisibility(
                DownloadManager.Request
                    .VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_MOVIES,
                "Rahgeer/$safeName"
            )

        return manager.enqueue(request)
    }

    fun getProgress(
        context: Context,
        downloadId: Long
    ): Int {

        val manager = context.getSystemService(
            Context.DOWNLOAD_SERVICE
        ) as DownloadManager

        val query = DownloadManager.Query()
            .setFilterById(downloadId)

        manager.query(query)?.use { cursor ->

            if (cursor.moveToFirst()) {

                val downloaded = cursor.getLong(
                    cursor.getColumnIndexOrThrow(
                        DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR
                    )
                )

                val total = cursor.getLong(
                    cursor.getColumnIndexOrThrow(
                        DownloadManager.COLUMN_TOTAL_SIZE_BYTES
                    )
                )

                if (total > 0) {
                    return ((downloaded * 100) / total)
                        .toInt()
                }
            }
        }

        return 0
    }

    fun isCompleted(
        context: Context,
        downloadId: Long
    ): Boolean {

        val manager = context.getSystemService(
            Context.DOWNLOAD_SERVICE
        ) as DownloadManager

        val query = DownloadManager.Query()
            .setFilterById(downloadId)

        manager.query(query)?.use { cursor ->

            if (cursor.moveToFirst()) {
                val status = cursor.getInt(
                    cursor.getColumnIndexOrThrow(
                        DownloadManager.COLUMN_STATUS
                    )
                )

                return status ==
                    DownloadManager.STATUS_SUCCESSFUL
            }
        }

        return false
    }
}
