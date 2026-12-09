trace window: 5374 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      46.0     0.57     1.17
AndroidOwner:measureAndLayout                           172      22.9     0.13     0.34
compose:lazy:prefetch:execute:urgent                     39      17.2     0.44     0.69
traversal                                                81      16.8     0.21     0.67
draw-VRI[MainActivity]                                   81      16.2     0.20     0.66
animation                                                74      15.9     0.22     0.42
input                                                    81      12.8     0.16     0.23
VRI[MainActivity]                                        81      12.6     0.16     0.22
compose:lazy:prefetch:measure                            57      11.8     0.21     0.35
Record View#draw()                                       81      11.6     0.14     0.58
TextStringSimpleNode::measure                           112      11.0     0.10     0.24
AndroidOwner:draw                                        80      10.2     0.13     0.56
compose:lazy:prefetch:compose                            57       9.2     0.16     0.24
Compose:recompose                                        96       7.4     0.08     0.20

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     568.7     7.11     8.41
Drawing  0.00  0.00 #.00 #.00                            80     561.7     7.02     8.31
eglSwapBuffersWithDamageKHR                              80     525.1     6.56     7.66
egl::Surface::swapWithDamage                             80     524.6     6.56     7.66
WindowSurfaceVk::swapImpl                                80     524.3     6.55     7.66
WindowSurfaceVk::present                                 80     524.1     6.55     7.65
QueuePresentKHR                                          80     519.0     6.49     7.52
flush commands                                           81      21.0     0.26     0.38
~GraphicBuffer                                           80      15.0     0.19     0.66
freeBuffer                                               80      14.9     0.19     0.66
queueBuffer                                             160      12.4     0.08     0.16
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.4     0.07     0.16
ContextVk::flushAndSubmitCommands                       162       5.5     0.03     0.13
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          80       5.1     0.06     0.11
