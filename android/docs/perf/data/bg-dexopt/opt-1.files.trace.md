trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      43.2     0.53     1.18
AndroidOwner:measureAndLayout                           173      21.3     0.12     0.33
compose:lazy:prefetch:execute:urgent                     42      18.8     0.45     0.72
traversal                                                81      16.2     0.20     0.65
draw-VRI[MainActivity]                                   81      15.6     0.19     0.64
animation                                                75      14.7     0.20     0.39
input                                                    81      11.7     0.15     0.22
VRI[MainActivity]                                        81      11.6     0.14     0.22
Record View#draw()                                       81      11.2     0.14     0.58
compose:lazy:prefetch:measure                            57      11.0     0.19     0.34
TextStringSimpleNode::measure                           112      10.2     0.09     0.24
compose:lazy:prefetch:compose                            57       9.9     0.17     0.28
AndroidOwner:draw                                        81       9.9     0.12     0.56
Compose:recompose                                        95       8.1     0.09     0.23

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     561.8     6.94     8.12
Drawing  0.00  0.00 #.00 #.00                            81     554.9     6.85     7.92
eglSwapBuffersWithDamageKHR                              81     518.1     6.40     7.33
egl::Surface::swapWithDamage                             81     517.6     6.39     7.33
WindowSurfaceVk::swapImpl                                81     517.3     6.39     7.32
WindowSurfaceVk::present                                 81     517.2     6.38     7.32
QueuePresentKHR                                          81     512.0     6.32     7.25
flush commands                                           81      20.8     0.26     0.36
~GraphicBuffer                                           81      15.1     0.19     0.45
freeBuffer                                               81      15.0     0.19     0.45
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.5     0.07     0.15
queueBuffer                                             162       9.4     0.06     0.17
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.5     0.03     0.09
