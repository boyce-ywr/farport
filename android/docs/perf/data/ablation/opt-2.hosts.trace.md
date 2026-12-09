trace window: 5384 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      98.2     1.21     1.98
AndroidOwner:measureAndLayout                           123      57.2     0.47     0.84
animation                                                73      49.7     0.68     1.04
compose:lazy:prefetch:compose                            45      36.2     0.80     1.22
Compose:recompose                                        45      26.1     0.58     0.89
compose:lazy:prefetch:execute:urgent                     16      25.7     1.61     2.50
traversal                                                81      25.1     0.31     0.88
draw-VRI[MainActivity]                                   81      24.5     0.30     0.87
input                                                    81      22.9     0.28     0.42
VRI[MainActivity]                                        81      22.7     0.28     0.42
Record View#draw()                                       81      20.2     0.25     0.82
compose:lazy:prefetch:measure                            45      19.7     0.44     0.73
AndroidOwner:draw                                        80      18.0     0.22     0.72
AndroidOwner:onTouch                                     96      17.9     0.19     0.54

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     472.1     5.83     6.97
Drawing  0.00  0.00 #.00 #.00                            81     465.5     5.75     6.89
eglSwapBuffersWithDamageKHR                              81     432.3     5.34     6.50
egl::Surface::swapWithDamage                             81     431.9     5.33     6.50
WindowSurfaceVk::swapImpl                                81     431.6     5.33     6.49
WindowSurfaceVk::present                                 81     431.4     5.33     6.49
QueuePresentKHR                                          81     426.2     5.26     6.43
flush commands                                           81      20.9     0.26     0.37
~GraphicBuffer                                           81      15.7     0.19     0.38
freeBuffer                                               81      15.6     0.19     0.37
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.8     0.07     0.17
queueBuffer                                             162       9.4     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.11
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       3.9     0.02     0.08
