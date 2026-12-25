package org.openintents.ssh.authentication

import android.os.Parcel
import android.os.Parcelable

// Parcel layout (int error, String message) must match the OpenIntents SSH
// Authentication API exactly, or unmarshalling provider results fails.
// Clean-room reimplementation of the API contract; original API (c) Christian
// Hagau, Apache License 2.0 (open-keychain/open-keychain sshauthentication-api).
class SshAuthenticationApiError(val error: Int, val message: String?) : Parcelable {

    companion object {
        const val CLIENT_SIDE_ERROR = -1
        const val GENERIC_ERROR = 0
        const val INCOMPATIBLE_API_VERSIONS = 1
        const val INTERNAL_ERROR = 2
        const val UNKNOWN_ACTION = -128
        const val NO_KEY_ID = -129
        const val NO_SUCH_KEY = -130
        const val NO_AUTH_KEY = -131
        const val INVALID_ALGORITHM = -254
        const val INVALID_HASH_ALGORITHM = -253

        @JvmField
        val CREATOR: Parcelable.Creator<SshAuthenticationApiError> =
            object : Parcelable.Creator<SshAuthenticationApiError> {
                override fun createFromParcel(inParcel: Parcel): SshAuthenticationApiError {
                    return SshAuthenticationApiError(
                        inParcel.readInt(),
                        inParcel.readString(),
                    )
                }

                override fun newArray(size: Int): Array<SshAuthenticationApiError?> {
                    return arrayOfNulls(size)
                }
            }
    }

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(error)
        dest.writeString(message)
    }

    override fun toString(): String =
        "SshAuthenticationApiError(error=$error, message=$message)"
}
