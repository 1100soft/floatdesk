package dev.floatdesk.client.media

import android.opengl.GLES11Ext
import android.opengl.GLES20
import dev.floatdesk.client.geometry.ViewProjection
import java.nio.ByteBuffer

/**
 * Draws the video picture into the current output. Create and use it on the GL thread.
 *
 * The shader goes from the output back to the video. Points are normalized and start at the top
 * left, as in the rest of the app; only `uv` and the texture matrices have y pointing up:
 * 1. Output to picture: the pane's frame, then fitting the picture's aspect.
 * 2. Picture to desktop: undo the gap between screens, and look up the correction that keeps
 *    straight lines straight on a curved surface. It fades out toward the edge of a screen.
 * 3. Desktop to source: where the focused window is not covered by others its own sharper capture,
 *    elsewhere the video, of which `videoCrop` selects the part to show. The window is read with a
 *    cubic filter, because the correction moves its pixels by fractions, where averaging the
 *    neighbors would lose what the capture gained. Both get the wearer's sharpening.
 *
 * Texture units: 0 video, 1 projection lookup, 3 window detail.
 */
internal class VideoPass(
    /** Size of the video in pixels. */
    private val videoWidth: Int,
    private val videoHeight: Int,
    private val detail: WindowDetailLayer,
) {
    private val program = GlProgram(VERTEX, FRAGMENT)
    private val corners = outputCorners()
    /** Holds a point per grid corner, each coordinate in two bytes. The smokes watch its name. */
    private var lookupTexture = 0
    private var lookupSize = 0 to 0
    private var uploadedProjection: ViewProjection? = null

    /**
     * [width] and [height] are the size of the output in pixels, [transform] the texture matrix of
     * the picture in [textureId], and [sourceAspect] the aspect of the part to show unless the
     * [mirror]'s crop has its own. Without a mirror the picture fills the output.
     */
    fun draw(
        width: Int,
        height: Int,
        textureId: Int,
        transform: FloatArray,
        mirror: VideoMirror?,
        sourceAspect: Float,
        sharpening: Float,
        projection: ViewProjection?,
        mapping: ScreenPresentation,
    ) {
        GLES20.glViewport(0, 0, width, height)
        program.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(program.uniform("video"), 0)
        GLES20.glUniformMatrix4fv(program.uniform("textureMatrix"), 1, false, transform, 0)
        // Active sampler types must use distinct texture units even when the branch is off.
        GLES20.glUniform1i(program.uniform("projectionMap"), 1)
        if (lookupTexture == 0) createLookup()
        setPane(mirror, sourceAspect)
        setWindowDetail()
        GLES20.glUniform1f(program.uniform("sharpenStrength"), sharpening)
        setProjection(projection)
        clear()
        val tiles = mirror?.tiles?.invoke()
        if (tiles == null) drawScreens(mapping)
        else drawTiles(tiles, mirror.aperture, sourceAspect, width, height, mapping)
    }

    /** Draw each tile like an output of its own, and leave the viewport at the whole output. */
    private fun drawTiles(
        tiles: List<VideoTile>,
        aperture: Pair<Float, Float>?,
        sourceAspect: Float,
        width: Int,
        height: Int,
        mapping: ScreenPresentation,
    ) {
        setPane(null, sourceAspect)
        for (tile in tiles) {
            val (x, y, w, h) = tileViewport(tile.output, aperture, width, height)
            GLES20.glViewport(x, y, w, h)
            setCrop(tile.crop)
            drawScreens(mapping)
        }
        GLES20.glViewport(0, 0, width, height)
    }

    private fun setPane(mirror: VideoMirror?, sourceAspect: Float) {
        GLES20.glUniform2f(program.uniform("framePadding"), mirror?.padX ?: 0f, mirror?.padY ?: 0f)
        GLES20.glUniform1i(program.uniform("framePinned"), if (mirror?.pinned == true) 1 else 0)
        GLES20.glUniform1i(
            program.uniform("transparentFit"),
            if (mirror?.transparentFit == true) 1 else 0,
        )
        GLES20.glUniform1f(program.uniform("paneAspect"), mirror?.aspect ?: 0f)
        GLES20.glUniform2f(
            program.uniform("paneAperture"),
            mirror?.aperture?.first ?: 0f,
            mirror?.aperture?.second ?: 0f,
        )
        val crop = mirror?.crop?.invoke()
        GLES20.glUniform1f(program.uniform("sourceAspect"), crop?.aspect ?: sourceAspect)
        setCrop(crop)
    }

    /** Show [crop] of the video. Points are shares of that part, and so is the size of a pixel. */
    private fun setCrop(crop: VideoCrop?) {
        val texel = videoTexel(crop, videoWidth, videoHeight)
        GLES20.glUniform2f(program.uniform("videoTexel"), texel.first, texel.second)
        GLES20.glUniform4f(
            program.uniform("videoCrop"),
            crop?.left ?: 0f,
            crop?.top ?: 0f,
            crop?.right ?: 1f,
            crop?.bottom ?: 1f,
        )
    }

    private fun setWindowDetail() {
        GLES20.glUniform1i(program.uniform("windowMaskCount"), minOf(16, detail.mask.size / 4))
        if (detail.mask.isNotEmpty())
            GLES20.glUniform4fv(
                program.uniform("windowMasks[0]"),
                minOf(16, detail.mask.size / 4),
                detail.mask,
                0,
            )
        val patch = detail.patch
        val focusWindow = patch?.rect
        GLES20.glUniform1i(program.uniform("windowEnabled"), if (focusWindow == null) 0 else 1)
        GLES20.glUniform4f(
            program.uniform("windowRect"),
            focusWindow?.left ?: 0f,
            focusWindow?.top ?: 0f,
            focusWindow?.right ?: 1f,
            focusWindow?.bottom ?: 1f,
        )
        GLES20.glUniform2f(
            program.uniform("windowContent"),
            patch?.contentWidth ?: 1f,
            patch?.contentHeight ?: 1f,
        )
        val (width, height) = detail.size
        GLES20.glUniform2f(program.uniform("windowPixels"), width.toFloat(), height.toFloat())
        GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, detail.textureId)
        GLES20.glUniform1i(program.uniform("windowLayer"), 3)
        GLES20.glUniformMatrix4fv(program.uniform("windowMatrix"), 1, false, detail.transform, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    /**
     * The driver wants a texture on every unit that the shader names, even one it does not read.
     */
    private fun createLookup() {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        lookupTexture = newTexture()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lookupTexture)
        interpolate(GLES20.GL_TEXTURE_2D)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            1,
            1,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            ByteBuffer.allocateDirect(4),
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun setProjection(projection: ViewProjection?) {
        GLES20.glUniform1i(program.uniform("projectionEnabled"), if (projection == null) 0 else 1)
        if (projection == null) return
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lookupTexture)
        if (uploadedProjection !== projection) upload(projection)
        GLES20.glUniform1i(program.uniform("projectionMap"), 1)
        GLES20.glUniform2f(
            program.uniform("projectionGrid"),
            projection.columns.toFloat(),
            projection.rows.toFloat(),
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    private fun upload(projection: ViewProjection) {
        val bytes =
            ByteBuffer.allocateDirect(projection.encodedRgba.size).put(projection.encodedRgba)
        bytes.position(0)
        val size = projection.columns + 1 to projection.rows + 1
        if (size != lookupSize) {
            interpolate(GLES20.GL_TEXTURE_2D)
            clampToEdge(GLES20.GL_TEXTURE_2D)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                GLES20.GL_RGBA,
                size.first,
                size.second,
                0,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                bytes,
            )
            lookupSize = size
        } else
            GLES20.glTexSubImage2D(
                GLES20.GL_TEXTURE_2D,
                0,
                0,
                0,
                size.first,
                size.second,
                GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE,
                bytes,
            )
        uploadedProjection = projection
    }

    private fun clear() {
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glClearColor(0f, 0f, 0f, 0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
    }

    /** The shader handles six screens at a time and leaves the pixels of others untouched. */
    private fun drawScreens(mapping: ScreenPresentation) {
        GLES20.glUniform1f(
            program.uniform("contentScale"),
            1f - mapping.spacing.coerceIn(0f, .15f),
        )
        val position = program.attribute("position")
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, corners)
        for (start in 0 until mapping.rects.size / 4 step ScreensPerDraw) {
            val count = minOf(ScreensPerDraw, mapping.rects.size / 4 - start)
            GLES20.glUniform1i(program.uniform("screenCount"), count)
            GLES20.glUniform4fv(program.uniform("screenRects[0]"), count, mapping.rects, start * 4)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
    }

    private companion object {
        /** Length of `screenRects` in the shader. */
        const val ScreensPerDraw = 6
        const val VERTEX =
            """
            attribute vec2 position;
            uniform mat4 textureMatrix;
            varying vec2 uv;
            varying vec2 sampleUV;
            void main() {
                gl_Position=vec4(position,0.0,1.0);
                uv=position*0.5+0.5;
                sampleUV=(textureMatrix*vec4(uv,0.0,1.0)).xy;
            }
        """
        const val FRAGMENT =
            """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES video;
            uniform mat4 textureMatrix;
            uniform samplerExternalOES windowLayer;
            uniform mat4 windowMatrix;
            uniform vec4 windowRect;
            uniform vec2 windowContent;
            uniform vec2 windowPixels;
            uniform int windowEnabled;
            uniform int windowMaskCount;
            uniform vec4 windowMasks[16];
            uniform int screenCount;
            uniform vec4 screenRects[6];
            uniform float contentScale;
            uniform sampler2D projectionMap;
            uniform vec2 projectionGrid;
            uniform int projectionEnabled;
            uniform float sharpenStrength;
            uniform vec2 videoTexel;
            uniform vec4 videoCrop;
            vec3 videoAt(vec2 point){
                point=mix(videoCrop.xy,videoCrop.zw,point);
                return texture2D(video,(textureMatrix*vec4(point.x,1.0-point.y,0.0,1.0)).xy).rgb;
            }
            vec3 sharpened(vec3 base,vec3 a,vec3 b,vec3 c,vec3 d){
                if(sharpenStrength<0.001)return base;
                vec3 weights=vec3(0.2126,0.7152,0.0722);
                float y=dot(base,weights);float blur=dot((a+b+c+d)*0.25,weights);
                float minimum=min(y,min(min(dot(a,weights),dot(b,weights)),min(dot(c,weights),dot(d,weights))));
                float maximum=max(y,max(max(dot(a,weights),dot(b,weights)),max(dot(c,weights),dot(d,weights))));
                float adjusted=clamp(y+sharpenStrength*(y-blur),minimum,maximum);
                return clamp(base+vec3(adjusted-y),0.0,1.0);
            }
            vec3 filteredVideo(vec2 point,vec4 bounds){
                vec2 lo=bounds.xy+videoTexel*0.5;vec2 hi=bounds.zw-videoTexel*0.5;
                vec3 base=videoAt(clamp(point,lo,hi));
                if(sharpenStrength<0.001)return base;
                vec3 a=videoAt(clamp(point+vec2(videoTexel.x,0.0),lo,hi));
                vec3 b=videoAt(clamp(point-vec2(videoTexel.x,0.0),lo,hi));
                vec3 c=videoAt(clamp(point+vec2(0.0,videoTexel.y),lo,hi));
                vec3 d=videoAt(clamp(point-vec2(0.0,videoTexel.y),lo,hi));
                return sharpened(base,a,b,c,d);
            }
            vec3 windowAt(vec2 pixel){
                pixel=clamp(pixel,vec2(0.5),windowContent*windowPixels-0.5)/windowPixels;
                return texture2D(windowLayer,(windowMatrix*vec4(pixel.x,1.0-pixel.y,0.0,1.0)).xy).rgb;
            }
            vec3 filteredWindow(vec2 local){
                vec2 pixel=local*windowContent*windowPixels;
                vec2 first=floor(pixel-0.5)+0.5;vec2 f=pixel-first;
                vec2 before=f*(-0.5+f*(1.0-0.5*f));
                vec2 after=f*f*(-0.5+0.5*f);
                vec2 second=f*(0.5+f*(2.0-1.5*f));
                vec2 middle=1.0-before-after;
                vec2 center=first+second/middle;
                vec3 base=windowAt(center);
                vec3 a=windowAt(vec2(first.x+2.0,center.y));vec3 b=windowAt(vec2(first.x-1.0,center.y));
                vec3 c=windowAt(vec2(center.x,first.y+2.0));vec3 d=windowAt(vec2(center.x,first.y-1.0));
                float own=middle.x*middle.y;
                vec4 around=vec4(after.x*middle.y,before.x*middle.y,middle.x*after.y,middle.x*before.y);
                vec3 color=(base*own+a*around.x+b*around.y+c*around.z+d*around.w)/(own+dot(around,vec4(1.0)));
                return sharpened(clamp(color,0.0,1.0),a,b,c,d);
            }
            varying vec2 uv;
            uniform vec2 framePadding;
            uniform int framePinned;
            uniform float paneAspect;
            uniform int transparentFit;
            uniform vec2 paneAperture;
            uniform float sourceAspect;
            void main() {
                vec2 point=vec2(uv.x,1.0-uv.y);
                if(transparentFit==1 && paneAspect>0.0){
                    vec2 fit=vec2(min(1.0,sourceAspect/paneAspect),min(1.0,paneAspect/sourceAspect));
                    vec2 offset=abs(point-0.5);
                    vec2 halfImage=paneAperture.x>0.0 ? paneAperture*0.5 : fit*(0.5-framePadding);
                    if(any(greaterThan(offset,halfImage))){
                        gl_FragColor=any(greaterThan(offset,halfImage+framePadding)) ? vec4(0.0)
                            : (framePinned==1 ? vec4(1.0,0.65,0.02,1.0) : vec4(0.015,0.02,0.03,1.0));
                        return;
                    }
                    point=(point-0.5)/(2.0*halfImage)+0.5;
                }else{
                    point=(point-framePadding)/(vec2(1.0)-2.0*framePadding);
                    if(any(lessThan(point,vec2(0.0))) || any(greaterThan(point,vec2(1.0)))){
                        gl_FragColor=framePinned==1?vec4(1.0,0.65,0.02,1.0):vec4(0.015,0.02,0.03,1.0);return;
                    }
                    if(paneAspect>0.0){
                        vec2 fit=vec2(min(1.0,sourceAspect/paneAspect),min(1.0,paneAspect/sourceAspect));
                        point=(point-0.5)/fit+0.5;
                        if(any(lessThan(point,vec2(0.0))) || any(greaterThan(point,vec2(1.0)))){gl_FragColor=vec4(0.015,0.02,0.03,1.0);return;}
                    }
                }
                bool found=false;
                gl_FragColor=vec4(0.0);
                for(int i=0;i<6;i++) {
                    if(i<screenCount) {
                        vec4 rect=screenRects[i];
                        vec2 center=(rect.xy+rect.zw)*0.5;
                        vec2 source=center+(point-center)/contentScale;
                        if(source.x>=rect.x && source.x<=rect.z && source.y>=rect.y && source.y<=rect.w) {
                            if(projectionEnabled==1) {
                                vec4 encodedLookup=texture2D(projectionMap,(point*projectionGrid+0.5)/(projectionGrid+1.0));
                                vec2 mapped=vec2(dot(encodedLookup.rg,vec2(65280.0,255.0)),dot(encodedLookup.ba,vec2(65280.0,255.0)))/65535.0;
                                vec2 local=(source-rect.xy)/(rect.zw-rect.xy);
                                vec2 edge=sin(clamp(local,0.0,1.0)*3.14159265359);
                                float weight=edge.x*edge.x*edge.y*edge.y;
                                vec2 limit=0.04*(rect.zw-rect.xy)*contentScale;
                                source=center+(point+clamp(mapped-point,-limit,limit)*weight-center)/contentScale;
                            }
                            bool windowHidden=false;
                            for(int m=0;m<16;m++){if(m<windowMaskCount){vec4 c=windowMasks[m];if(source.x>=c.x && source.x<=c.z && source.y>=c.y && source.y<=c.w)windowHidden=true;}}
                            if(windowEnabled==1 && !windowHidden && source.x>=windowRect.x && source.x<=windowRect.z && source.y>=windowRect.y && source.y<=windowRect.w){
                                vec2 local=(source-windowRect.xy)/(windowRect.zw-windowRect.xy);
                                gl_FragColor=vec4(filteredWindow(local),1.0);
                                found=true;break;
                            }
                            gl_FragColor=vec4(filteredVideo(source,vec4(0.0,0.0,1.0,1.0)),1.0);
                            found=true;
                            break;
                        }
                    }
                }
                if(!found) discard;
            }
        """
    }
}
