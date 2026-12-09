trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      46.0     0.57     1.23
AndroidOwner:measureAndLayout                           166      22.6     0.14     0.45
traversal                                                81      17.9     0.22     0.74
draw-VRI[MainActivity]                                   81      17.3     0.21     0.73
animation                                                73      15.9     0.22     0.33
compose:lazy:prefetch:compose                            46      14.0     0.30     0.46
Record View#draw()                                       81      12.9     0.16     0.67
input                                                    81      11.8     0.15     0.25
Compose:recompose                                        46      11.7     0.25     0.40
VRI[MainActivity]                                        81      11.6     0.14     0.25
compose:lazy:prefetch:execute:urgent                     18      11.4     0.63     0.81
compose:lazy:prefetch:measure                            46      10.8     0.23     0.46
AndroidOwner:draw                                        81      10.6     0.13     0.65
TextStringSimpleNode::measure                           107       9.5     0.09     0.24

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     488.9     6.04     6.88
Drawing  0.00  0.00 #.00 #.00                            81     481.9     5.95     6.79
eglSwapBuffersWithDamageKHR                              81     447.4     5.52     6.31
egl::Surface::swapWithDamage                             81     446.9     5.52     6.30
WindowSurfaceVk::swapImpl                                81     446.6     5.51     6.30
WindowSurfaceVk::present                                 81     446.4     5.51     6.30
QueuePresentKHR                                          81     441.2     5.45     6.24
flush commands                                           81      21.5     0.27     0.35
~GraphicBuffer                                           81      15.2     0.19     0.31
freeBuffer                                               81      15.1     0.19     0.31
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.9     0.07     0.15
queueBuffer                                             162       9.3     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.09
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.0     0.02     0.08
