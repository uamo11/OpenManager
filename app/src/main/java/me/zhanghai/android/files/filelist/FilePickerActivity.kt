/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/**
 * The explorer, to choose a file for another screen. [FileListActivity] is singleTop: asked for a file
 * from itself, it would get the request instead of opening, and the answer would be "canceled" at once.
 */
class FilePickerActivity : FileListActivity()
