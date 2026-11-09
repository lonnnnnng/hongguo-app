// SPDX-License-Identifier: GPL-3.0-only
// long: EGL 的生产者连接可以显式销毁，切回 MediaCodec 前必须释放同一 Surface。
#include <EGL/egl.h>
#include <GLES2/gl2.h>
struct Bvc2Surface {
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    ANativeWindow* window = nullptr;
    GLuint program = 0;
    GLuint textures[3] = {};
    jobject javaSurface = nullptr;

    void close(JNIEnv* env) {
        if (display != EGL_NO_DISPLAY) {
            if (context != EGL_NO_CONTEXT && surface != EGL_NO_SURFACE) {
                eglMakeCurrent(display, surface, surface, context);
                glDeleteTextures(3, textures);
                if (program) glDeleteProgram(program);
            }
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
            eglTerminate(display);
        }
        if (window) ANativeWindow_release(window);
        if (javaSurface) env->DeleteGlobalRef(javaSurface);
        display = EGL_NO_DISPLAY; context = EGL_NO_CONTEXT; surface = EGL_NO_SURFACE;
        window = nullptr; javaSurface = nullptr; program = 0;
    }

    static GLuint shader(GLenum type, const char* text) {
        GLuint id = glCreateShader(type);
        glShaderSource(id, 1, &text, nullptr); glCompileShader(id);
        GLint ok = 0; glGetShaderiv(id, GL_COMPILE_STATUS, &ok);
        if (!ok) { glDeleteShader(id); return 0; }
        return id;
    }

    bool open(JNIEnv* env, jobject target) {
        close(env);
        window = ANativeWindow_fromSurface(env, target);
        if (!window) return false;
        javaSurface = env->NewGlobalRef(target);
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) return false;
        const EGLint attrs[] = {EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
            EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_NONE};
        EGLConfig config; EGLint count = 0;
        if (!eglChooseConfig(display, attrs, &config, 1, &count) || count == 0) return false;
        EGLint visual; eglGetConfigAttrib(display, config, EGL_NATIVE_VISUAL_ID, &visual);
        ANativeWindow_setBuffersGeometry(window, 0, 0, visual);
        const EGLint ctxAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, ctxAttrs);
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE || !eglMakeCurrent(display, surface, surface, context)) return false;
        const char* vertex = "attribute vec2 p; attribute vec2 t; varying vec2 uv; void main(){gl_Position=vec4(p,0.,1.);uv=t;}";
        const char* fragment = "precision mediump float; varying vec2 uv; uniform sampler2D y; uniform sampler2D u; uniform sampler2D v; uniform mat3 m; uniform vec3 offset; void main(){vec3 c=vec3(texture2D(y,uv).r,texture2D(u,uv).r,texture2D(v,uv).r)-offset;gl_FragColor=vec4(m*c,1.);}";
        GLuint vs = shader(GL_VERTEX_SHADER, vertex), fs = shader(GL_FRAGMENT_SHADER, fragment);
        if (!vs || !fs) { if(vs) glDeleteShader(vs); if(fs) glDeleteShader(fs); return false; }
        program = glCreateProgram(); glAttachShader(program, vs); glAttachShader(program, fs);
        glBindAttribLocation(program, 0, "p"); glBindAttribLocation(program, 1, "t");
        glLinkProgram(program); glDeleteShader(vs); glDeleteShader(fs);
        GLint ok = 0; glGetProgramiv(program, GL_LINK_STATUS, &ok); if (!ok) return false;
        glUseProgram(program); glGenTextures(3, textures);
        const char* names[] = {"y", "u", "v"};
        for (int i = 0; i < 3; i++) {
            glActiveTexture(GL_TEXTURE0+i); glBindTexture(GL_TEXTURE_2D, textures[i]);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glUniform1i(glGetUniformLocation(program, names[i]), i);
        }
        return glGetError() == GL_NO_ERROR;
    }

    bool render(JNIEnv* env, jobject target, const uint8_t* bytes, int w, int h, int colorspace, int rotation, bool fullRange) {
        if (!javaSurface || !env->IsSameObject(javaSurface, target)) {
            if (!open(env, target)) { close(env); return false; }
        }
        if (!eglMakeCurrent(display, surface, surface, context)) return false;
        EGLint screenW = 0, screenH = 0;
        if (!eglQuerySurface(display, surface, EGL_WIDTH, &screenW) ||
            !eglQuerySurface(display, surface, EGL_HEIGHT, &screenH) || screenW <= 0 || screenH <= 0) return false;
        glViewport(0, 0, screenW, screenH); glUseProgram(program);
        // long: YUV 平面本身无填充行，上传严格按帧宽；竖向翻转匹配 Android Surface 的坐标。
        const GLfloat positions[] = {-1,-1, 1,-1, -1,1, 1,1};
        GLfloat texcoords[] = {0,1, 1,1, 0,0, 1,0};
        // long: MP4 的旋转作用于纹理，通知给播放器的尺寸同时交换，保留横竖屏语义。
        for (int i = 0; i < 4; i++) {
            float u = texcoords[2*i], v = texcoords[2*i+1];
            if (rotation == 90) { texcoords[2*i] = v; texcoords[2*i+1] = 1-u; }
            else if (rotation == 180) { texcoords[2*i] = 1-u; texcoords[2*i+1] = 1-v; }
            else if (rotation == 270) { texcoords[2*i] = 1-v; texcoords[2*i+1] = u; }
        }
        glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, positions);
        glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 0, texcoords);
        glEnableVertexAttribArray(0); glEnableVertexAttribArray(1); glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        for (int i = 0; i < 3; i++) {
            int width = i ? (w+1)/2 : w, height = i ? (h+1)/2 : h;
            glActiveTexture(GL_TEXTURE0+i); glBindTexture(GL_TEXTURE_2D, textures[i]);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_LUMINANCE, width, height, 0, GL_LUMINANCE, GL_UNSIGNED_BYTE, bytes);
            bytes += width*height;
        }
        const GLfloat bt601[] = {1.1644,1.1644,1.1644, 0,-0.3918,2.0172, 1.5960,-0.8130,0};
        const GLfloat bt709[] = {1.1644,1.1644,1.1644, 0,-0.2132,2.1124, 1.7927,-0.5329,0};
        const GLfloat bt2020[] = {1.1644,1.1644,1.1644, 0,-0.1873,2.1418, 1.6787,-0.6504,0};
        GLfloat matrix[9];
        const GLfloat* limited = colorspace==2?bt709:(colorspace==3?bt2020:bt601);
        for (int i = 0; i < 9; i++) matrix[i] = limited[i] * (fullRange ? (i < 3 ? 219.f/255.f : 224.f/255.f) : 1.f);
        glUniform3f(glGetUniformLocation(program,"offset"), fullRange ? 0.f : 16.f/255.f, 128.f/255.f, 128.f/255.f);
        glUniformMatrix3fv(glGetUniformLocation(program,"m"),1,GL_FALSE,matrix);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        bool ok = glGetError() == GL_NO_ERROR && eglSwapBuffers(display, surface);
        return ok;
    }
};
