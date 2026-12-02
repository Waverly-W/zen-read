package com.zenread.core.model

/**
 * A shelf folder (文件夹, called a group in storage and sync); [id] is its uuid. [parentId] is
 * the folder it sits in, null at the top level. It may name a folder that no longer exists, or
 * (after concurrent moves on two devices) form a cycle; readers treat such folders as top level.
 */
data class BookGroup(
    val id: String,
    val name: String,
    val createdAt: Long,
    val parentId: String? = null,
)
