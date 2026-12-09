trace window: 5372 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     104.9     1.30     2.52
AndroidOwner:measureAndLayout                           168      58.3     0.35     0.92
animation                                                75      48.7     0.65     1.36
compose:lazy:prefetch:compose                            45      39.7     0.88     1.90
traversal                                                81      31.6     0.39     1.08
draw-VRI[MainActivity]                                   81      30.9     0.38     1.07
compose:lazy:prefetch:execute:urgent                     19      29.9     1.57     2.01
Compose:recompose                                        45      29.7     0.66     1.46
Record View#draw()                                       81      26.3     0.32     1.00
input                                                    81      24.1     0.30     0.55
VRI[MainActivity]                                        81      24.0     0.30     0.55
AndroidOwner:onTouch                                     96      19.1     0.20     0.78
AndroidOwner:draw                                        80      18.5     0.23     0.79
compose:lazy:prefetch:measure                            45      17.9     0.40     0.63

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     466.6     5.76     6.68
Drawing  0.00  0.00 #.00 #.00                            81     459.7     5.68     6.59
eglSwapBuffersWithDamageKHR                              81     426.0     5.26     6.17
egl::Surface::swapWithDamage                             81     425.5     5.25     6.16
WindowSurfaceVk::swapImpl                                81     425.3     5.25     6.16
WindowSurfaceVk::present                                 81     425.1     5.25     6.16
QueuePresentKHR                                          81     420.5     5.19     6.12
flush commands                                           81      21.3     0.26     0.42
~GraphicBuffer                                           81      14.7     0.18     0.29
freeBuffer                                               81      14.6     0.18     0.29
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.7     0.07     0.15
queueBuffer                                             162       9.3     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       4.9     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.2     0.03     0.10
