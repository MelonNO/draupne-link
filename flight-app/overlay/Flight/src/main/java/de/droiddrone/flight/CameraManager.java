/*
 *  This file is part of DroidDrone.
 *
 *  DroidDrone is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  DroidDrone is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with DroidDrone.  If not, see <https://www.gnu.org/licenses/>.
 *
 *  Modified for DRAUPNE Link (fleet): the SITL lab's camera (BenchCam) in the rig's build alone - asked first behind
 *  BenchCam.BUILT_IN, a constant false in every released app, so the step is compiled out there.
 */

package de.droiddrone.flight;

import android.content.Context;

public class CameraManager {
    private final Context context;
    private final Config config;
    private UsbCamera usbCamera;
    private InternalCamera internalCamera;
    private Camera labCamera;

    public CameraManager(Context context, Config config) {
        this.context = context;
        this.config = config;
    }

    public Camera getCamera(){
        if (BenchCam.BUILT_IN && BenchCam.wanted()) { // the rig's build only: not in a released app
            if (labCamera == null) labCamera = BenchCam.create(context, config);
            if (labCamera != null) {
                closeUsbAndInternal();
                return labCamera;
            }
        }
        if (labCamera != null) {
            labCamera.close();
            labCamera = null;
        }
        if (config.isUseUsbCamera()){
            if (usbCamera == null) usbCamera = new UsbCamera(context, config);
            if (internalCamera != null){
                internalCamera.close();
                internalCamera = null;
            }
            return usbCamera;
        }else{
            if (internalCamera == null) internalCamera = new InternalCamera(context, config);
            if (usbCamera != null){
                usbCamera.close();
                usbCamera = null;
            }
            return internalCamera;
        }
    }

    private void closeUsbAndInternal() {
        if (internalCamera != null) {
            internalCamera.close();
            internalCamera = null;
        }
        if (usbCamera != null) {
            usbCamera.close();
            usbCamera = null;
        }
    }

    public void close(){
        closeUsbAndInternal();
        if (labCamera != null) {
            labCamera.close();
            labCamera = null;
        }
    }
}
